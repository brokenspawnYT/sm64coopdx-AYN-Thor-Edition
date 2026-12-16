#ifdef __ANDROID__

#include <jni.h>
#include <math.h>
#include <string.h>
#include <pthread.h>
#include <stdint.h>

#include "types.h"
#include "surface_terrains.h"
#include "engine/surface_load.h"
#include "game/area.h"
#include "game/level_update.h"
#include "pc/network/network_player.h"
#include "minimap_android.h"

#define MM_SIZE 256

static pthread_mutex_t sLock = PTHREAD_MUTEX_INITIALIZER;

static uint32_t sBase[MM_SIZE * MM_SIZE]; // ARGB, 0 = empty
static float    sBounds[3];               // centerX, centerZ, halfSize (world units)
static int      sVersion = 0;

// per player: active, x, z, yaw (radians), isLocal
#define MM_PLAYER_FLOATS 5
static float sPlayers[MAX_PLAYERS * MM_PLAYER_FLOATS];
static int   sPlayerCount = 0;

static s16 sLastLevel = -1;
static s16 sLastArea  = -1;
static s32 sLastSurfaceCount = -1;

static void mm_for_each_floor(void (*fn)(struct Surface *, void *), void *ctx) {
    for (int z = 0; z < NUM_CELLS; z++) {
        for (int x = 0; x < NUM_CELLS; x++) {
            struct SurfaceNode *node = gStaticSurfacePartition[z][x][SPATIAL_PARTITION_FLOORS].next;
            while (node != NULL) {
                struct Surface *s = node->surface;
                if (s != NULL
                    && s->type != SURFACE_DEATH_PLANE
                    && s->type != SURFACE_VERTICAL_WIND
                    && s->normal.y > 0.01f) {
                    fn(s, ctx);
                }
                node = node->next;
            }
        }
    }
}

struct MmExtent { float minX, maxX, minZ, maxZ, minY, maxY; int any; };

static void mm_extent_cb(struct Surface *s, void *ctx) {
    struct MmExtent *e = (struct MmExtent *)ctx;
    s16 *v[3] = { s->vertex1, s->vertex2, s->vertex3 };
    for (int i = 0; i < 3; i++) {
        float x = v[i][0], y = v[i][1], z = v[i][2];
        if (!e->any) { e->minX = e->maxX = x; e->minZ = e->maxZ = z; e->minY = e->maxY = y; e->any = 1; continue; }
        if (x < e->minX) e->minX = x;
        if (x > e->maxX) e->maxX = x;
        if (z < e->minZ) e->minZ = z;
        if (z > e->maxZ) e->maxZ = z;
        if (y < e->minY) e->minY = y;
        if (y > e->maxY) e->maxY = y;
    }
}

struct MmRaster { float left, top, scale; float minY, rangeY; uint32_t *px; };

static uint32_t mm_shade(const struct MmRaster *r, const struct Surface *s, float y) {
    float t = (r->rangeY > 1.0f) ? (y - r->minY) / r->rangeY : 0.5f;
    if (t < 0.f) t = 0.f;
    if (t > 1.f) t = 1.f;
    // base: dark blue-grey (low) to light grey-green (high)
    float rC = 50.f + 150.f * t, gC = 70.f + 150.f * t, bC = 95.f + 110.f * t;
    // steep slopes slightly darker
    float slope = s->normal.y; // 1 = flat
    float k = 0.55f + 0.45f * slope;
    rC *= k; gC *= k; bC *= k;
    if (s->type == SURFACE_BURNING) { rC = 220.f; gC = 70.f; bC = 30.f; }
    return 0xFF000000u | ((uint32_t)rC << 16) | ((uint32_t)gC << 8) | (uint32_t)bC;
}

static void mm_raster_cb(struct Surface *s, void *ctx) {
    struct MmRaster *r = (struct MmRaster *)ctx;
    float ax = (s->vertex1[0] - r->left) * r->scale, ay = (s->vertex1[2] - r->top) * r->scale;
    float bx = (s->vertex2[0] - r->left) * r->scale, by = (s->vertex2[2] - r->top) * r->scale;
    float cx = (s->vertex3[0] - r->left) * r->scale, cy = (s->vertex3[2] - r->top) * r->scale;

    float minX = fminf(ax, fminf(bx, cx)), maxX = fmaxf(ax, fmaxf(bx, cx));
    float minY = fminf(ay, fminf(by, cy)), maxY = fmaxf(ay, fmaxf(by, cy));
    int x0 = (int)floorf(minX), x1 = (int)ceilf(maxX);
    int y0 = (int)floorf(minY), y1 = (int)ceilf(maxY);
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 > MM_SIZE - 1) x1 = MM_SIZE - 1;
    if (y1 > MM_SIZE - 1) y1 = MM_SIZE - 1;

    float den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy);
    float avgY = (s->vertex1[1] + s->vertex2[1] + s->vertex3[1]) / 3.0f;
    uint32_t col = mm_shade(r, s, avgY);

    for (int py = y0; py <= y1; py++) {
        for (int px = x0; px <= x1; px++) {
            float fx = px + 0.5f, fy = py + 0.5f;
            int inside;
            if (fabsf(den) < 1e-6f) {
                inside = 1; // degenerate (thin) triangle: still mark its bbox pixels
            } else {
                float w1 = ((by - cy) * (fx - cx) + (cx - bx) * (fy - cy)) / den;
                float w2 = ((cy - ay) * (fx - cx) + (ax - cx) * (fy - cy)) / den;
                float w3 = 1.0f - w1 - w2;
                inside = (w1 >= -0.05f && w2 >= -0.05f && w3 >= -0.05f);
            }
            if (!inside) continue;
            uint32_t *dst = &r->px[py * MM_SIZE + px];
            // higher floors win when overlapping; store height in nothing, so
            // approximate by only overwriting empty pixels or brighter ones
            if (*dst == 0 || ((col & 0xFF) > (*dst & 0xFF))) *dst = col;
        }
    }
}

static void mm_rebuild_base(void) {
    struct MmExtent e = { 0 };
    mm_for_each_floor(mm_extent_cb, &e);

    uint32_t tmp[MM_SIZE * MM_SIZE];
    memset(tmp, 0, sizeof(tmp));
    float bounds[3] = { 0.f, 0.f, 8192.f };

    if (e.any) {
        float cx = (e.minX + e.maxX) * 0.5f;
        float cz = (e.minZ + e.maxZ) * 0.5f;
        float half = fmaxf(e.maxX - e.minX, e.maxZ - e.minZ) * 0.5f * 1.05f;
        if (half < 512.f) half = 512.f;
        bounds[0] = cx; bounds[1] = cz; bounds[2] = half;

        struct MmRaster r;
        r.left = cx - half;
        r.top = cz - half;
        r.scale = (float)MM_SIZE / (2.0f * half);
        r.minY = e.minY;
        r.rangeY = e.maxY - e.minY;
        r.px = tmp;
        mm_for_each_floor(mm_raster_cb, &r);
    }

    pthread_mutex_lock(&sLock);
    memcpy(sBase, tmp, sizeof(sBase));
    memcpy(sBounds, bounds, sizeof(sBounds));
    sVersion++;
    pthread_mutex_unlock(&sLock);
}

void minimap_update(void) {
    s32 surfaceCount = gNumStaticSurfaces + gNumSOCSurfaces;
    if (gCurrLevelNum != sLastLevel || gCurrAreaIndex != sLastArea || surfaceCount != sLastSurfaceCount) {
        sLastLevel = gCurrLevelNum;
        sLastArea = gCurrAreaIndex;
        sLastSurfaceCount = surfaceCount;
        mm_rebuild_base();
    }

    float tmp[MAX_PLAYERS * MM_PLAYER_FLOATS];
    int count = 0;
    int localIdx = (gNetworkPlayerLocal != NULL) ? gNetworkPlayerLocal->localIndex : 0;

    for (int i = 0; i < MAX_PLAYERS; i++) {
        struct NetworkPlayer *np = &gNetworkPlayers[i];
        struct MarioState *m = &gMarioStates[i];
        if (!np->connected || m->marioObj == NULL) continue;
        if (np->currLevelNum != gCurrLevelNum || np->currAreaIndex != gCurrAreaIndex) continue;

        float *o = &tmp[count * MM_PLAYER_FLOATS];
        o[0] = (float)i;
        o[1] = m->pos[0];
        o[2] = m->pos[2];
        o[3] = (float)m->faceAngle[1] * (3.14159265f / 32768.0f);
        o[4] = (i == localIdx) ? 1.0f : 0.0f;
        count++;
    }

    pthread_mutex_lock(&sLock);
    memcpy(sPlayers, tmp, sizeof(float) * count * MM_PLAYER_FLOATS);
    sPlayerCount = count;
    pthread_mutex_unlock(&sLock);
}

// ---------------------------------------------------------------- JNI

JNIEXPORT jint JNICALL Java_com_maniscat2_sm64coopdx_MinimapView_nativeGetVersion(JNIEnv *env, jclass cls) {
    pthread_mutex_lock(&sLock);
    int v = sVersion;
    pthread_mutex_unlock(&sLock);
    return v;
}

// pixels: int[256*256], bounds: float[3]
JNIEXPORT void JNICALL Java_com_maniscat2_sm64coopdx_MinimapView_nativeCopyBase(JNIEnv *env, jclass cls, jintArray pixels, jfloatArray bounds) {
    pthread_mutex_lock(&sLock);
    (*env)->SetIntArrayRegion(env, pixels, 0, MM_SIZE * MM_SIZE, (const jint *)sBase);
    (*env)->SetFloatArrayRegion(env, bounds, 0, 3, sBounds);
    pthread_mutex_unlock(&sLock);
}

// out: float[MAX_PLAYERS * 5]; returns number of players written
JNIEXPORT jint JNICALL Java_com_maniscat2_sm64coopdx_MinimapView_nativeCopyPlayers(JNIEnv *env, jclass cls, jfloatArray out) {
    pthread_mutex_lock(&sLock);
    int n = sPlayerCount;
    (*env)->SetFloatArrayRegion(env, out, 0, n * MM_PLAYER_FLOATS, sPlayers);
    pthread_mutex_unlock(&sLock);
    return n;
}

#endif // __ANDROID__
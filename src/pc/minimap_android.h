#ifndef MINIMAP_ANDROID_H
#define MINIMAP_ANDROID_H

#ifdef __ANDROID__

void minimap_update(void);
#else
static inline void minimap_update(void) {}
#endif

#endif

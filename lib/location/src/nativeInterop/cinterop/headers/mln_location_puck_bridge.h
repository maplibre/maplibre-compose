#ifndef MLN_LOCATION_PUCK_BRIDGE_H
#define MLN_LOCATION_PUCK_BRIDGE_H

#include <dlfcn.h>
#include <stddef.h>

extern void mln_location_puck_entry(void);

static inline const char *mln_location_puck_image_path(void) {
  Dl_info info;
  if (dladdr((const void *)&mln_location_puck_entry, &info) != 0 && info.dli_fname != NULL) {
    return info.dli_fname;
  }
  return NULL;
}

#endif

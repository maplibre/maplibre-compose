#ifndef MLN_LOCATION_PUCK_BRIDGE_H
#define MLN_LOCATION_PUCK_BRIDGE_H

#include <stdint.h>

extern void mln_location_puck_entry(void);

static inline uintptr_t mln_location_puck_entry_address(void) {
  return (uintptr_t)&mln_location_puck_entry;
}

#endif

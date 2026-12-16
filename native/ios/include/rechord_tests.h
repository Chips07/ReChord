/*
 * Test-only entry points of the native/ios wrapper, in librechordnative-tests.a
 * (built with RECHORD_TESTS) and the test cinterop alone; the app's library has none.
 *
 * Copyright (C) 2026 the ReChord authors.
 *
 * This program is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation, either version 3 of the License, or (at your option)
 * any later version. It is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details: <https://www.gnu.org/licenses/>.
 */
#ifndef RECHORD_TESTS_H
#define RECHORD_TESTS_H

#include "rechord_native.h"

#ifdef __cplusplus
extern "C" {
#endif

/** Puts the first landing of each seek after its target, so the re-seek further back runs. */
void rc_decoder_test_land_late(rc_decoder *decoder, int on);

/** Samples decoded since open, kept or dropped: what seeks cost. */
int64_t rc_decoder_test_decoded(const rc_decoder *decoder);

/** Packets read since open: what seeks cost in reading. */
int64_t rc_decoder_test_packets(const rc_decoder *decoder);

/** Linear mode: the sample the decoder last started clean at. */
int64_t rc_decoder_test_clean_from(const rc_decoder *decoder);

#ifdef __cplusplus
}
#endif

#endif

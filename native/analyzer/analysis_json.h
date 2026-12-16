/*
 * Ported from Orchard (https://github.com/SFG5453/Orchard).
 *
 * Copyright (C) 2026 SFG545 (original Orchard implementation)
 * Copyright (C) 2026 Kushagra Singh (BitChord adaptation)
 *
 * Orchard's original source is licensed under the GNU Affero General Public
 * License, version 3 or later. Per AGPLv3 section 13, this file is combined
 * here into BitChord -- a work licensed under the GNU General Public
 * License, version 3 or later -- and remains itself governed by the AGPLv3
 * as part of that combination.
 *
 * This program is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero
 * General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

// The whole-track analyzer's result as JSON, for every bridge to it: the JNI
// one (app, desktop) and the C one for iOS (native/ios/rechord_analysis.cpp).
//
// AnalysisResult carries about twenty fields including strings, which is more
// than is worth marshalling field by field across a bridge. It is serialized to
// JSON instead: analysis runs once per track, so the cost is irrelevant
// beside the decode around it, and a string is far easier to log and to test
// against than a hand-packed buffer.
//
// Only the subset the transition policy actually reads is emitted. Chroma,
// the mid and high energy curves, loudness, peak and dynamic range are
// computed by the analyzer but nothing downstream consumes them, and emitting
// them would mean three more float arrays per track for no reader.

#pragma once

#include <string>

#include "analyzer/audio_analysis.h"

namespace bitchord {
namespace smart {

// [result] as the JSON object TrackFeatures.parse reads.
std::string AnalysisJson(const AnalysisResult& result);

}  // namespace smart
}  // namespace bitchord

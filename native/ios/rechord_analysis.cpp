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

// The Automix analyser (native/analyzer) for the iOS app: the same entry
// points the JNI bridge in app/src/main/cpp/jni/analysis_jni.cpp gives the
// phone and the desktop, as C for Kotlin/Native cinterop. Modelled on that
// bridge, so it carries the same Orchard terms.
#include "rechord_native.h"

#include <cstdlib>
#include <cstring>
#include <new>
#include <string>
#include <vector>

#include "analyzer/analysis_json.h"
#include "analyzer/audio_analysis.h"
#include "analyzer/resampler.h"

struct rc_samples {
    std::vector<float> data;
    size_t capacity = 0;
};

namespace {

char *AnalyzeToJson(const std::vector<float> &input, double sample_rate, double duration) {
    const std::string json = bitchord::smart::AnalysisJson(
        bitchord::smart::AnalyzeAudio(input, sample_rate, duration));
    char *out = static_cast<char *>(std::malloc(json.size() + 1));
    if (out) std::memcpy(out, json.c_str(), json.size() + 1);
    return out;
}

}  // namespace

extern "C" {

rc_samples *rc_samples_new(int64_t capacity) {
    if (capacity <= 0) return nullptr;
    try {
        auto *buffer = new rc_samples();
        buffer->data.reserve(static_cast<size_t>(capacity));
        buffer->capacity = static_cast<size_t>(capacity);
        return buffer;
    } catch (...) {
        return nullptr;
    }
}

int rc_samples_append(rc_samples *buffer, const float *samples, int64_t count) {
    if (!buffer || !samples || count <= 0) return count == 0;
    if (buffer->data.size() + static_cast<size_t>(count) > buffer->capacity) return 0;
    // Within the reservation: no reallocation, so no second copy of what is held.
    buffer->data.insert(buffer->data.end(), samples, samples + count);
    return 1;
}

int64_t rc_samples_count(const rc_samples *buffer) {
    return buffer ? static_cast<int64_t>(buffer->data.size()) : 0;
}

char *rc_samples_analyze(rc_samples *buffer, double sample_rate, double duration) {
    if (!buffer || buffer->data.empty()) return nullptr;
    try {
        return AnalyzeToJson(buffer->data, sample_rate, duration);
    } catch (...) {
        return nullptr;
    }
}

void rc_samples_free(rc_samples *buffer) {
    delete buffer;
}

char *rc_analyze(const float *samples, int64_t count, double sample_rate, double duration) {
    if (!samples || count <= 0) return nullptr;
    try {
        const std::vector<float> input(samples, samples + count);
        return AnalyzeToJson(input, sample_rate, duration);
    } catch (...) {
        return nullptr;
    }
}

double rc_analysis_rate(void) {
    // The rate the analyser's window and hop constants assume (as analysis_jni.cpp).
    return 11025.0;
}

float *rc_resample(const float *samples, int64_t count, double input_rate, double output_rate, int64_t *produced) {
    if (produced) *produced = 0;
    if (!samples || count <= 0) return nullptr;
    try {
        const std::vector<float> input(samples, samples + count);
        const std::vector<float> out = bitchord::smart::Resample(input, input_rate, output_rate);
        if (out.empty()) return nullptr;
        float *copy = static_cast<float *>(std::malloc(out.size() * sizeof(float)));
        if (!copy) {
            if (produced) *produced = -1;
            return nullptr;
        }
        std::memcpy(copy, out.data(), out.size() * sizeof(float));
        if (produced) *produced = static_cast<int64_t>(out.size());
        return copy;
    } catch (...) {
        if (produced) *produced = -1;  // a failure, not an input too short to give anything
        return nullptr;
    }
}

void rc_free(void *memory) {
    std::free(memory);
}

}  // extern "C"

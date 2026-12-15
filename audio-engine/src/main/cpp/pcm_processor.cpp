#include "pcm_processor.h"

#include <algorithm>
#include <cmath>

namespace audiolame {

PcmResampler::PcmResampler(int inRate, int inChannels, int outRate, int outChannels)
        : inRate_(inRate > 0 ? inRate : 44100),
          inChannels_(inChannels > 0 ? inChannels : 1),
          outRate_(outRate > 0 ? outRate : 44100),
          outChannels_(outChannels == 2 ? 2 : 1),
          ratio_(static_cast<double>(inRate_) / static_cast<double>(outRate_)),
          phase_(0.0),
          hasLastFrame_(false),
          lastFrame_{0, 0} {}

void PcmResampler::reset() {
    phase_ = 0.0;
    hasLastFrame_ = false;
    lastFrame_[0] = 0;
    lastFrame_[1] = 0;
}

int16_t PcmResampler::clamp16(double sample) {
    if (sample > 32767.0) return 32767;
    if (sample < -32768.0) return -32768;
    return static_cast<int16_t>(std::lrint(sample));
}

void PcmResampler::readNormalizedFrame(const int16_t *input, int frameIndex, int16_t outPair[2]) const {
    const int base = frameIndex * inChannels_;
    if (inChannels_ == 1) {
        int16_t v = input[base];
        outPair[0] = v;
        outPair[1] = v;
    } else {
        int16_t l = input[base];
        int16_t r = input[base + 1];
        if (outChannels_ == 1) {
            int16_t mono = static_cast<int16_t>((static_cast<int32_t>(l) + static_cast<int32_t>(r)) / 2);
            outPair[0] = mono;
            outPair[1] = mono;
        } else {
            outPair[0] = l;
            outPair[1] = r;
        }
    }
}

void PcmResampler::process(const int16_t *input, int inFrames, std::vector<int16_t> &output) {
    output.clear();
    if (input == nullptr || inFrames <= 0) {
        return;
    }

    // Fast path: identical sample rate
    if (inRate_ == outRate_) {
        output.resize(static_cast<size_t>(inFrames) * static_cast<size_t>(outChannels_));
        if (inChannels_ == outChannels_) {
            std::copy(input, input + static_cast<size_t>(inFrames) * static_cast<size_t>(inChannels_), output.begin());
        } else {
            int16_t pair[2];
            for (int i = 0; i < inFrames; ++i) {
                readNormalizedFrame(input, i, pair);
                if (outChannels_ == 1) {
                    output[static_cast<size_t>(i)] = pair[0];
                } else {
                    output[static_cast<size_t>(i) * 2] = pair[0];
                    output[static_cast<size_t>(i) * 2 + 1] = pair[1];
                }
            }
        }
        readNormalizedFrame(input, inFrames - 1, lastFrame_);
        hasLastFrame_ = true;
        return;
    }

    const auto estimatedOut = static_cast<size_t>(std::ceil(static_cast<double>(inFrames) / ratio_)) + 4;
    output.reserve(estimatedOut * static_cast<size_t>(outChannels_));

    while (phase_ < static_cast<double>(inFrames)) {
        const int idx0 = static_cast<int>(std::floor(phase_));
        const double frac = phase_ - static_cast<double>(idx0);

        int16_t s0[2];
        int16_t s1[2];

        if (idx0 < 0) {
            if (hasLastFrame_) {
                s0[0] = lastFrame_[0];
                s0[1] = lastFrame_[1];
            } else {
                readNormalizedFrame(input, 0, s0);
            }
            readNormalizedFrame(input, 0, s1);
        } else if (idx0 + 1 < inFrames) {
            readNormalizedFrame(input, idx0, s0);
            readNormalizedFrame(input, idx0 + 1, s1);
        } else {
            readNormalizedFrame(input, inFrames - 1, s0);
            s1[0] = s0[0];
            s1[1] = s0[1];
        }

        const double left = static_cast<double>(s0[0]) + (static_cast<double>(s1[0]) - static_cast<double>(s0[0])) * frac;
        if (outChannels_ == 1) {
            output.push_back(clamp16(left));
        } else {
            const double right = static_cast<double>(s0[1]) + (static_cast<double>(s1[1]) - static_cast<double>(s0[1])) * frac;
            output.push_back(clamp16(left));
            output.push_back(clamp16(right));
        }

        phase_ += ratio_;
    }

    phase_ -= static_cast<double>(inFrames);
    readNormalizedFrame(input, inFrames - 1, lastFrame_);
    hasLastFrame_ = true;
}

} // namespace audiolame

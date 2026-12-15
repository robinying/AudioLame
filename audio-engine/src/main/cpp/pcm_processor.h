#ifndef AUDIOLAME_PCM_PROCESSOR_H
#define AUDIOLAME_PCM_PROCESSOR_H

#include <cstdint>
#include <vector>

namespace audiolame {

/**
 * Stateful linear resampler + channel normalizer for streaming 16-bit PCM chunks.
 * Maintains fractional phase across chunk boundaries to avoid clicks/discontinuities.
 */
class PcmResampler {
public:
    PcmResampler(int inRate, int inChannels, int outRate, int outChannels);

    void reset();

    /**
     * Converts interleaved 16-bit PCM [inFrames * inChannels] to [outFrames * outChannels].
     */
    void process(const int16_t *input, int inFrames, std::vector<int16_t> &output);

private:
    int inRate_;
    int inChannels_;
    int outRate_;
    int outChannels_;
    double ratio_;
    double phase_;
    bool hasLastFrame_;
    int16_t lastFrame_[2];

    static int16_t clamp16(double sample);
    void readNormalizedFrame(const int16_t *input, int frameIndex, int16_t outPair[2]) const;
};

} // namespace audiolame

#endif // AUDIOLAME_PCM_PROCESSOR_H

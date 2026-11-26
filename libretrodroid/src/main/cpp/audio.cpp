/*
 *     Copyright (C) 2019  Filippo Scognamiglio
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include "log.h"

#include "audio.h"

#include <chrono>
#include "genkantap.h"
#include <cmath>
#include <memory>

namespace libretrodroid {

Audio::Audio(int32_t sampleRate, double refreshRate, bool preferLowLatencyAudio) {
    LOGI("Audio initialization has been called with input sample rate %d", sampleRate);

    contentRefreshRate = refreshRate;
    inputSampleRate = sampleRate;
    audioLatencySettings = findBestLatencySettings(preferLowLatencyAudio);
    initializeStream();
}

bool Audio::initializeStream() {
    LOGI("Using low latency stream: %d", audioLatencySettings->useLowLatencyStream);

    int32_t audioBufferSize = computeAudioBufferSize();

    oboe::AudioStreamBuilder builder;
    builder.setChannelCount(2);
    builder.setDirection(oboe::Direction::Output);
    builder.setFormat(oboe::AudioFormat::I16);
    builder.setDataCallback(this);
    builder.setErrorCallback(this);

    if (audioLatencySettings->useLowLatencyStream) {
        builder.setPerformanceMode(oboe::PerformanceMode::LowLatency);
    } else {
        builder.setFramesPerCallback(audioBufferSize / 10);
    }

    oboe::Result result = builder.openManagedStream(stream);
    if (result == oboe::Result::OK) {
        baseConversionFactor = (double) inputSampleRate / stream->getSampleRate();
        fifoBuffer = std::make_unique<oboe::FifoBuffer>(2, audioBufferSize);
        temporaryAudioBuffer = std::unique_ptr<int16_t[]>(new int16_t[audioBufferSize]);
        latencyTuner = std::make_unique<oboe::LatencyTuner>(*stream);
        // Genkan: what the device gave, for a game with no sound.
        LOGI("Audio stream open on device %d: %d Hz, performance mode %s (asked %s), sharing %s, %s",
             stream->getDeviceId(), stream->getSampleRate(), oboe::convertToText(stream->getPerformanceMode()),
             audioLatencySettings->useLowLatencyStream ? "LowLatency" : "None",
             oboe::convertToText(stream->getSharingMode()), oboe::convertToText(stream->getAudioApi()));
        GenkanTap::getInstance().setAudioProblem("");
        return true;
    } else {
        LOGE("Failed to create stream. Error: %s", oboe::convertToText(result));
        stream = nullptr;
        latencyTuner = nullptr;
        // Genkan: a low-latency stream that won't open is tried once more as a plain one; one that
        // still won't is said on screen (the player asks GenkanTap), never left silent.
        if (audioLatencySettings->useLowLatencyStream) {
            LOGI("Trying a plain stream instead of a low-latency one");
            audioLatencySettings = std::make_unique<AudioLatencySettings>(DEFAULT_LATENCY_SETTINGS);
            return initializeStream();
        }
        GenkanTap::getInstance().setAudioProblem(std::string("the sound stream wouldn't open (") + oboe::convertToText(result) + ")");
        return false;
    }
}

std::unique_ptr<Audio::AudioLatencySettings> Audio::findBestLatencySettings(bool preferLowLatencyAudio) {
    if (oboe::AudioStreamBuilder::isAAudioRecommended() && preferLowLatencyAudio) {
        return std::make_unique<AudioLatencySettings>(LOW_LATENCY_SETTINGS);
    } else {
        return std::make_unique<AudioLatencySettings>(DEFAULT_LATENCY_SETTINGS);
    }
}

int32_t Audio::computeAudioBufferSize() {
    double maxLatency = computeMaximumLatency();
    LOGI("Average audio latency set to: %f ms", maxLatency * 0.5);
    double sampleRateDivisor = 500.0 / maxLatency;
    return roundToEven(inputSampleRate / sampleRateDivisor);
}

double Audio::computeMaximumLatency() const {
    double maxLatency = (audioLatencySettings->bufferSizeInVideoFrames / contentRefreshRate) * 1000;
    return std::max(maxLatency, 32.0);
}

void Audio::start() {
    startRequested = true;
    if (stream != nullptr)
        stream->requestStart();
}

void Audio::stop() {
    startRequested = false;
    if (stream != nullptr)
        stream->requestStop();
}

void Audio::write(const int16_t *data, size_t frames) {
    int32_t taken = fifoBuffer->write(data, frames * 2);
    // TRIAL: the core's sound per wall-clock second, against its own rate.
    static int64_t trialStart = 0, trialWritten = 0, trialDropped = 0, trialCalls = 0;
    int64_t now = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count();
    if (trialStart == 0) trialStart = now;
    trialWritten += (int64_t) frames;
    trialDropped += (int64_t) frames - taken / 2;
    trialCalls++;
    if (now - trialStart >= 10000) {
        LOGI("TRIAL audio in: %.1f frames/s over %.1f s, %.1f dropped/s, %lld writes, core rate %.0f",
             trialWritten * 1000.0 / (now - trialStart), (now - trialStart) / 1000.0,
             trialDropped * 1000.0 / (now - trialStart), (long long) trialCalls, (double) inputSampleRate);
        trialStart = now; trialWritten = 0; trialDropped = 0; trialCalls = 0;
    }
}

void Audio::setPlaybackSpeed(const double newPlaybackSpeed) {
    playbackSpeed = newPlaybackSpeed;
}

oboe::DataCallbackResult Audio::onAudioReady(oboe::AudioStream *oboeStream, void *audioData, int32_t numFrames) {
    double dynamicBufferFactor = computeDynamicBufferConversionFactor(0.001 * numFrames);
    double finalConversionFactor = baseConversionFactor * dynamicBufferFactor * playbackSpeed;

    // When using low-latency stream, numFrames is very low (~100) and the dynamic buffer scaling doesn't work with rounding.
    // By keeping track of the "fractional" frames we can keep the error smaller.
    framesToSubmit += numFrames * finalConversionFactor;
    int32_t currentFramesToSubmit = std::round(framesToSubmit);
    framesToSubmit -= currentFramesToSubmit;

    int32_t samplesRead = fifoBuffer->readNow(temporaryAudioBuffer.get(), currentFramesToSubmit * 2);

    auto outputArray = reinterpret_cast<int16_t *>(audioData);
    resampler.resample(temporaryAudioBuffer.get(), currentFramesToSubmit, outputArray, numFrames);

    callbacksSinceReport++;
    framesReadSinceReport += samplesRead / 2;
    for (int32_t i = 0; i < numFrames * 2; i++) {
        peakOutSinceReport = std::max(peakOutSinceReport, std::abs((int32_t) outputArray[i]));
    }

    latencyTuner->tune();

    // Genkan: every ten seconds of sound, the stream's state, its underruns and how full the
    // buffer is, so a game with no sound can be told apart from a stream that isn't playing.
    framesSinceReport += numFrames;
    if (framesSinceReport >= oboeStream->getSampleRate() * 10) {
        auto xruns = oboeStream->getXRunCount();
        LOGI("Audio stream on device %d: %s, %d underruns, buffer %d of %d samples; %d callbacks asked %lld frames, read %lld from the buffer, peak out %d of 32767",
             oboeStream->getDeviceId(), oboe::convertToText(oboeStream->getState()), xruns ? xruns.value() : -1,
             fifoBuffer->getFullFramesAvailable(), fifoBuffer->getBufferCapacityInFrames(),
             callbacksSinceReport, (long long) framesSinceReport, (long long) framesReadSinceReport, peakOutSinceReport);
        framesSinceReport = 0;
        callbacksSinceReport = 0;
        framesReadSinceReport = 0;
        peakOutSinceReport = 0;
    }

    return oboe::DataCallbackResult::Continue;
}

// To prevent audio buffer overruns or underruns we set up a PI controller. The idea is to run the
// audio slower when the buffer is empty and faster when it's full.
double Audio::computeDynamicBufferConversionFactor(double dt) {
    double framesCapacityInBuffer = fifoBuffer->getBufferCapacityInFrames();
    double framesAvailableInBuffer = fifoBuffer->getFullFramesAvailable();

    // Error is represented by normalized distance to half buffer utilization. Range [-1.0, 1.0]
    double errorMeasure = (framesCapacityInBuffer - 2.0f * framesAvailableInBuffer) / framesCapacityInBuffer;

    errorIntegral += errorMeasure * dt;

    // Wikipedia states that human ear resolution is around 3.6 Hz within the octave of 1000–2000 Hz.
    // This changes continuously, so we should try to keep it a very low value.
    double proportionalAdjustment = std::clamp(kp * errorMeasure, -maxp, maxp);

    // Ki is a lot lower, so it's safe if it exceeds the ear threshold. Hopefully convergence will
    // be slow enough to be not perceptible. We need to battle test this value.
    double integralAdjustment = std::clamp(ki * errorIntegral, -maxi, maxi);

    double finalAdjustment = proportionalAdjustment + integralAdjustment;

    LOGD("Audio speed adjustments (p: %f) (i: %f)", proportionalAdjustment, integralAdjustment);

    return 1.0 - (finalAdjustment);
}

int32_t Audio::roundToEven(int32_t x) {
    return (x / 2) * 2;
}

// Genkan: every error the stream reports is logged, before and after it closes.
bool Audio::onError(oboe::AudioStream* oboeStream, oboe::Result result) {
    LOGI("Audio stream error on device %d: %s", oboeStream->getDeviceId(), oboe::convertToText(result));
    return false;
}

void Audio::onErrorAfterClose(oboe::AudioStream* oldStream, oboe::Result result) {
    AudioStreamErrorCallback::onErrorAfterClose(oldStream, result);
    LOGI("Stream error in oboe::onErrorAfterClose %s", oboe::convertToText(result));

    // Genkan: a stream that died for any other reason than its device going away is opened again
    // once, as a plain stream; if it won't open, the player says so.
    if (result != oboe::Result::ErrorDisconnected) {
        if (reopenedAfterError) {
            GenkanTap::getInstance().setAudioProblem(std::string("the sound stopped (") + oboe::convertToText(result) + ")");
            return;
        }
        reopenedAfterError = true;
        audioLatencySettings = std::make_unique<AudioLatencySettings>(DEFAULT_LATENCY_SETTINGS);
    }

    initializeStream();
    if (startRequested) {
        start();
    }
}

} //namespace libretrodroid

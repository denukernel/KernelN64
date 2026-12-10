#define NOMINMAX
#include <windows.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <wrl/client.h>
#include <jni.h>
#include <cstdio>
#include <memory>
#include <new>
#include <string>

using Microsoft::WRL::ComPtr;

namespace {
constexpr UINT32 AUDIO_RATE = 44100;
constexpr LONGLONG SECOND = 10000000;

struct EncoderError {
    const char* operation;
    HRESULT code;
};

void check(HRESULT result, const char* operation) {
    if (FAILED(result)) throw EncoderError{operation, result};
}

void report(JNIEnv* env, const EncoderError& error) {
    if (env->ExceptionCheck()) return;
    char message[180];
    std::snprintf(message, sizeof(message), "%s (Windows Media Foundation error 0x%08lX).",
                  error.operation, static_cast<unsigned long>(error.code));
    env->ThrowNew(env->FindClass("java/io/IOException"), message);
}

class Encoder {
public:
    Encoder(UINT32 width, UINT32 height, UINT32 frameRate, UINT32 bitrate)
        : width(width), height(height), frameRate(frameRate), bitrate(bitrate), audioBytes(AUDIO_RATE / frameRate * 4) {}
    ~Encoder() {
        writer.Reset();
        if (mediaStarted) MFShutdown();
        if (comStarted) CoUninitialize();
    }

    void open(const wchar_t* path) {
        check(CoInitializeEx(nullptr, COINIT_MULTITHREADED), "Could not start Windows COM");
        comStarted = true;
        check(MFStartup(MF_VERSION), "Could not start Media Foundation");
        mediaStarted = true;
        ComPtr<IMFAttributes> attributes;
        check(MFCreateAttributes(&attributes, 1), "Could not create encoder settings");
        check(attributes->SetUINT32(MF_SINK_WRITER_DISABLE_THROTTLING, TRUE), "Could not set encoder timing");
        check(MFCreateSinkWriterFromURL(path, nullptr, attributes.Get(), &writer), "Could not open MP4 output");

        auto videoOutput = videoType(MFVideoFormat_H264);
        check(videoOutput->SetUINT32(MF_MT_AVG_BITRATE, bitrate),
              "Could not set video bitrate");
        check(writer->AddStream(videoOutput.Get(), &videoStream), "Could not add H.264 video");
        auto videoInput = videoType(MFVideoFormat_NV12);
        check(videoInput->SetUINT32(MF_MT_DEFAULT_STRIDE, width), "Could not set video stride");
        check(writer->SetInputMediaType(videoStream, videoInput.Get(), nullptr), "H.264 encoder unavailable");

        auto audioOutput = audioType(MFAudioFormat_AAC);
        check(audioOutput->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, 16000), "Could not set AAC bitrate");
        check(writer->AddStream(audioOutput.Get(), &audioStream), "Could not add AAC audio");
        auto audioInput = audioType(MFAudioFormat_PCM);
        check(audioInput->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, AUDIO_RATE * 4), "Could not set PCM byte rate");
        check(audioInput->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, 4), "Could not set PCM alignment");
        check(writer->SetInputMediaType(audioStream, audioInput.Get(), nullptr), "AAC encoder unavailable");
        check(writer->BeginWriting(), "Could not start MP4 recording");
    }

    void write(JNIEnv* env, jintArray rgb, jbyteArray pcm) {
        const DWORD pixels = width * height;
        if (env->GetArrayLength(rgb) != static_cast<jsize>(pixels)
            || env->GetArrayLength(pcm) != static_cast<jsize>(audioBytes))
            throw EncoderError{"Invalid recording frame size", E_INVALIDARG};
        auto video = sampleBuffer(pixels * 3 / 2);
        BYTE* bytes = nullptr;
        check(video->Lock(&bytes, nullptr, nullptr), "Could not lock video buffer");
        jint* image = env->GetIntArrayElements(rgb, nullptr);
        if (image != nullptr) {
            convertNv12(image, bytes);
            env->ReleaseIntArrayElements(rgb, image, JNI_ABORT);
        }
        check(video->Unlock(), "Could not unlock video buffer");
        if (image == nullptr) return;

        auto audio = sampleBuffer(audioBytes);
        check(audio->Lock(&bytes, nullptr, nullptr), "Could not lock PCM buffer");
        env->GetByteArrayRegion(pcm, 0, audioBytes, reinterpret_cast<jbyte*>(bytes));
        check(audio->Unlock(), "Could not unlock PCM buffer");
        if (env->ExceptionCheck()) return;

        LONGLONG time = frames * SECOND / frameRate;
        LONGLONG duration = (frames + 1) * SECOND / frameRate - time;
        writeSample(videoStream, video.Get(), time, duration);
        writeSample(audioStream, audio.Get(), time, duration);
        frames++;
    }

    void finish() {
        check(writer->Finalize(), "Could not finish MP4 recording");
    }

private:
    const UINT32 width, height, frameRate, bitrate;
    const DWORD audioBytes;
    DWORD videoStream = 0, audioStream = 0;
    LONGLONG frames = 0;
    bool comStarted = false, mediaStarted = false;
    ComPtr<IMFSinkWriter> writer;

    ComPtr<IMFMediaType> videoType(const GUID& subtype) const {
        ComPtr<IMFMediaType> type;
        check(MFCreateMediaType(&type), "Could not create video format");
        check(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video), "Could not set video type");
        check(type->SetGUID(MF_MT_SUBTYPE, subtype), "Could not set video codec");
        check(MFSetAttributeSize(type.Get(), MF_MT_FRAME_SIZE, width, height), "Could not set frame size");
        check(MFSetAttributeRatio(type.Get(), MF_MT_FRAME_RATE, frameRate, 1), "Could not set frame rate");
        check(MFSetAttributeRatio(type.Get(), MF_MT_PIXEL_ASPECT_RATIO, 1, 1), "Could not set pixel aspect");
        check(type->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive), "Could not set scan mode");
        check(type->SetUINT32(MF_MT_YUV_MATRIX, MFVideoTransferMatrix_BT709), "Could not set color matrix");
        check(type->SetUINT32(MF_MT_VIDEO_NOMINAL_RANGE, MFNominalRange_16_235), "Could not set color range");
        return type;
    }

    static ComPtr<IMFMediaType> audioType(const GUID& subtype) {
        ComPtr<IMFMediaType> type;
        check(MFCreateMediaType(&type), "Could not create audio format");
        check(type->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Audio), "Could not set audio type");
        check(type->SetGUID(MF_MT_SUBTYPE, subtype), "Could not set audio codec");
        check(type->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, AUDIO_RATE), "Could not set audio sample rate");
        check(type->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2), "Could not set stereo audio");
        check(type->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16), "Could not set audio depth");
        return type;
    }

    static ComPtr<IMFMediaBuffer> sampleBuffer(DWORD capacity) {
        ComPtr<IMFMediaBuffer> buffer;
        check(MFCreateMemoryBuffer(capacity, &buffer), "Could not allocate a recording buffer");
        check(buffer->SetCurrentLength(capacity), "Could not set recording buffer size");
        return buffer;
    }

    void writeSample(DWORD stream, IMFMediaBuffer* buffer, LONGLONG time, LONGLONG duration) {
        ComPtr<IMFSample> sample;
        check(MFCreateSample(&sample), "Could not create recording sample");
        check(sample->AddBuffer(buffer), "Could not attach recording data");
        check(sample->SetSampleTime(time), "Could not set recording timestamp");
        check(sample->SetSampleDuration(duration), "Could not set recording duration");
        check(writer->WriteSample(stream, sample.Get()), "Could not write recording data");
    }

    static BYTE luma(int r, int g, int b) {
        return static_cast<BYTE>(16 + ((47 * r + 157 * g + 16 * b + 128) >> 8));
    }

    void convertNv12(const jint* rgb, BYTE* output) const {
        BYTE* chroma = output + width * height;
        for (UINT32 y = 0; y < height; y += 2) {
            for (UINT32 x = 0; x < width; x += 2) {
                UINT32 top = y * width + x, bottom = top + width;
                int r = 0, g = 0, b = 0;
                const UINT32 locations[] = {top, top + 1, bottom, bottom + 1};
                for (UINT32 location : locations) {
                    int pixel = rgb[location];
                    int red = (pixel >> 16) & 255, green = (pixel >> 8) & 255, blue = pixel & 255;
                    output[location] = luma(red, green, blue);
                    r += red;
                    g += green;
                    b += blue;
                }
                *chroma++ = static_cast<BYTE>(128 + ((-26 * r - 87 * g + 112 * b + 512) >> 10));
                *chroma++ = static_cast<BYTE>(128 + ((112 * r - 102 * g - 10 * b + 512) >> 10));
            }
        }
    }
};
}

extern "C" JNIEXPORT jlong JNICALL Java_kerneln64_ui_Mp4Encoder_openConfigured(
        JNIEnv* env, jclass, jstring path, jint width, jint height, jint frameRate, jint bitrate) {
    try {
        if (width <= 0 || width > 1280 || height <= 0 || height > 1280 || (width & 1) || (height & 1))
            throw EncoderError{"Invalid MP4 dimensions", E_INVALIDARG};
        if ((frameRate != 30 && frameRate != 60) || bitrate < 500000 || bitrate > 20000000)
            throw EncoderError{"Invalid MP4 quality settings", E_INVALIDARG};
        auto encoder = std::make_unique<Encoder>(width, height, frameRate, bitrate);
        std::wstring filename(env->GetStringLength(path), L'\0');
        env->GetStringRegion(path, 0, static_cast<jsize>(filename.size()), reinterpret_cast<jchar*>(filename.data()));
        if (env->ExceptionCheck()) return 0;
        encoder->open(filename.c_str());
        return reinterpret_cast<jlong>(encoder.release());
    } catch (const EncoderError& error) {
        report(env, error);
    } catch (const std::bad_alloc&) {
        report(env, {"Could not allocate MP4 encoder", E_OUTOFMEMORY});
    }
    return 0;
}

extern "C" JNIEXPORT void JNICALL Java_kerneln64_ui_Mp4Encoder_write(
        JNIEnv* env, jclass, jlong handle, jintArray rgb, jbyteArray pcm) {
    try {
        reinterpret_cast<Encoder*>(handle)->write(env, rgb, pcm);
    } catch (const EncoderError& error) {
        report(env, error);
    }
}

extern "C" JNIEXPORT void JNICALL Java_kerneln64_ui_Mp4Encoder_close(
        JNIEnv* env, jclass, jlong handle, jboolean finish) {
    std::unique_ptr<Encoder> encoder(reinterpret_cast<Encoder*>(handle));
    try {
        if (finish) encoder->finish();
    } catch (const EncoderError& error) {
        report(env, error);
    }
}

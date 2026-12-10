#define NOMINMAX
#include <windows.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mfreadwrite.h>
#include <wrl/client.h>
#include <jni.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <new>
#include <string>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {
constexpr LONGLONG SECOND = 10000000;
constexpr UINT32 PCM_RATE = 44100;
constexpr DWORD PCM_FRAME_BYTES = 4;
constexpr DWORD NO_STREAM = static_cast<DWORD>(-1);

struct MediaError { const char* message; HRESULT code; };

void check(HRESULT result, const char* message) {
    if (FAILED(result)) throw MediaError{message, result};
}

void report(JNIEnv* env, const MediaError& error) {
    if (env->ExceptionCheck()) return;
    char message[200];
    std::snprintf(message, sizeof(message), "%s (Media Foundation 0x%08lX).", error.message,
                  static_cast<unsigned long>(error.code));
    env->ThrowNew(env->FindClass("java/io/IOException"), message);
}

std::wstring pathFromJava(JNIEnv* env, jstring path) {
    std::wstring result(env->GetStringLength(path), L'\0');
    env->GetStringRegion(path, 0, static_cast<jsize>(result.size()), reinterpret_cast<jchar*>(result.data()));
    if (env->ExceptionCheck()) throw MediaError{"Could not read recording path", E_INVALIDARG};
    return result;
}

class MediaPlatform {
public:
    MediaPlatform() {
        HRESULT result = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        if (result != RPC_E_CHANGED_MODE) check(result, "Could not start Windows COM");
        ownsApartment = SUCCEEDED(result);
        result = MFStartup(MF_VERSION);
        if (FAILED(result) && ownsApartment) CoUninitialize();
        check(result, "Could not start Media Foundation");
    }

    ~MediaPlatform() {
        MFShutdown();
        if (ownsApartment) CoUninitialize();
    }

private:
    bool ownsApartment = false;
};

ComPtr<IMFMediaType> mediaType(const GUID& major, const GUID& subtype) {
    ComPtr<IMFMediaType> type;
    check(MFCreateMediaType(&type), "Could not create media format");
    check(type->SetGUID(MF_MT_MAJOR_TYPE, major), "Could not set media type");
    check(type->SetGUID(MF_MT_SUBTYPE, subtype), "Could not set media codec");
    return type;
}

class RecordingSource {
public:
    RecordingSource(const wchar_t* path, bool preview) {
        ComPtr<IMFAttributes> attributes;
        check(MFCreateAttributes(&attributes, 1), "Could not create reader settings");
        if (preview) check(attributes->SetUINT32(MF_SOURCE_READER_ENABLE_VIDEO_PROCESSING, TRUE),
                           "Could not set up preview color conversion");
        check(MFCreateSourceReaderFromURL(path, attributes.Get(), &reader), "Could not open the recording");
        PROPVARIANT durationValue{};
        check(reader->GetPresentationAttribute(MF_SOURCE_READER_MEDIASOURCE, MF_PD_DURATION, &durationValue),
              "Could not read recording duration");
        if (durationValue.vt == VT_UI8) duration = static_cast<LONGLONG>(durationValue.uhVal.QuadPart);
        PropVariantClear(&durationValue);
        check(reader->SetStreamSelection(MF_SOURCE_READER_ALL_STREAMS, FALSE), "Could not select recording tracks");
        for (DWORD index = 0;; index++) {
            ComPtr<IMFMediaType> type;
            HRESULT result = reader->GetNativeMediaType(index, 0, &type);
            if (result == MF_E_INVALIDSTREAMNUMBER) break;
            check(result, "Could not inspect a recording track");
            GUID major{};
            check(type->GetGUID(MF_MT_MAJOR_TYPE, &major), "Could not identify a recording track");
            if (major == MFMediaType_Video && video == NO_STREAM) {
                video = index;
                videoType = type;
            } else if (major == MFMediaType_Audio && audio == NO_STREAM) {
                audio = index;
            }
        }
        if (duration <= 0 || video == NO_STREAM) throw MediaError{"The file has no playable video", MF_E_INVALIDMEDIATYPE};
        check(MFGetAttributeSize(videoType.Get(), MF_MT_FRAME_SIZE, &width, &height), "Could not read video dimensions");
        check(MFGetAttributeRatio(videoType.Get(), MF_MT_FRAME_RATE, &rate, &rateDenominator), "Could not read video frame rate");
        if (width == 0 || height == 0 || width > 3840 || height > 3840 || rate == 0 || rateDenominator == 0)
            throw MediaError{"Unsupported recording dimensions or frame rate", MF_E_INVALIDMEDIATYPE};
        frameDuration = std::max<LONGLONG>(1, SECOND * rateDenominator / rate);
    }

    ComPtr<IMFMediaType> decode(DWORD stream, const GUID& major, const GUID& subtype) {
        auto requested = mediaType(major, subtype);
        if (subtype == MFAudioFormat_PCM) {
            check(requested->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2), "Could not set stereo PCM");
            check(requested->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, PCM_RATE), "Could not set PCM sample rate");
            check(requested->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16), "Could not set PCM bit depth");
            check(requested->SetUINT32(MF_MT_AUDIO_BLOCK_ALIGNMENT, PCM_FRAME_BYTES), "Could not set PCM alignment");
            check(requested->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, PCM_RATE * PCM_FRAME_BYTES), "Could not set PCM byte rate");
        }
        check(reader->SetStreamSelection(stream, TRUE), "Could not select recording track");
        check(reader->SetCurrentMediaType(stream, nullptr, requested.Get()), "Could not decode recording track");
        ComPtr<IMFMediaType> decoded;
        check(reader->GetCurrentMediaType(stream, &decoded), "Could not read the decoded format");
        return decoded;
    }

    ComPtr<IMFSample> seekFrame(LONGLONG position) {
        position = std::clamp<LONGLONG>(position, 0, std::max<LONGLONG>(0, duration - frameDuration));
        PROPVARIANT seek{};
        seek.vt = VT_I8;
        seek.hVal.QuadPart = position;
        check(reader->SetCurrentPosition(GUID_NULL, seek), "Could not seek in the recording");
        ComPtr<IMFSample> previous;
        for (;;) {
            DWORD flags = 0;
            LONGLONG time = 0;
            ComPtr<IMFSample> sample;
            check(reader->ReadSample(video, 0, nullptr, &flags, &time, &sample), "Could not decode the preview frame");
            if (sample) {
                if (time > position) return previous ? previous : sample;
                if (time == position) return sample;
                previous = sample;
            }
            if (flags & MF_SOURCE_READERF_ENDOFSTREAM) break;
        }
        if (!previous) throw MediaError{"No video frame at this position", MF_E_END_OF_STREAM};
        return previous;
    }

    MediaPlatform platform;
    ComPtr<IMFSourceReader> reader;
    ComPtr<IMFMediaType> videoType;
    DWORD video = NO_STREAM, audio = NO_STREAM;
    LONGLONG duration = 0, frameDuration = 0;
    UINT32 width = 0, height = 0, rate = 0, rateDenominator = 0;
};

void copyRgbFrame(IMFSample* sample, IMFMediaType* format, UINT32 width, UINT32 height, jint* output) {
    ComPtr<IMFMediaBuffer> buffer;
    check(sample->ConvertToContiguousBuffer(&buffer), "Could not access preview pixels");
    ComPtr<IMF2DBuffer> surface;
    BYTE* data = nullptr;
    LONG stride = 0;
    const size_t rowBytes = static_cast<size_t>(width) * sizeof(jint);
    if (SUCCEEDED(buffer.As(&surface))) {
        check(surface->Lock2D(&data, &stride), "Could not lock the preview surface");
    } else {
        UINT32 encodedStride = 0;
        if (SUCCEEDED(format->GetUINT32(MF_MT_DEFAULT_STRIDE, &encodedStride))) stride = static_cast<LONG>(encodedStride);
        else check(MFGetStrideForBitmapInfoHeader(MFVideoFormat_RGB32.Data1, width, &stride), "Could not read preview stride");
        DWORD size = 0;
        check(buffer->Lock(&data, nullptr, &size), "Could not lock preview pixels");
        size_t pitch = stride < 0 ? -static_cast<LONGLONG>(stride) : stride;
        if (pitch * (height - 1) + rowBytes > size) {
            buffer->Unlock();
            throw MediaError{"Incomplete preview frame", MF_E_INVALIDMEDIATYPE};
        }
        if (stride < 0) data += pitch * (height - 1);
    }
    size_t pitch = stride < 0 ? -static_cast<LONGLONG>(stride) : stride;
    if (pitch >= rowBytes) {
        for (UINT32 y = 0; y < height; y++) {
            std::memcpy(output + static_cast<size_t>(y) * width, data + static_cast<LONGLONG>(y) * stride, rowBytes);
        }
    }
    if (surface) check(surface->Unlock2D(), "Could not unlock the preview surface");
    else check(buffer->Unlock(), "Could not unlock preview pixels");
    if (pitch < rowBytes) throw MediaError{"Invalid preview stride", MF_E_INVALIDMEDIATYPE};
}

struct KeptRange { LONGLONG from, to, destination; };

std::vector<KeptRange> keptRanges(const std::vector<jlong>& cuts, LONGLONG duration) {
    std::vector<KeptRange> kept;
    LONGLONG cursor = 0, destination = 0;
    for (size_t i = 0; i < cuts.size(); i += 2) {
        LONGLONG start = cuts[i], end = cuts[i + 1];
        // The editor exposes milliseconds, rounding the final partial millisecond up.
        if (end > duration && end - duration < 10000) end = duration;
        if (start < cursor || end <= start || end > duration) throw MediaError{"Invalid recording cut range", E_INVALIDARG};
        if (cursor < start) {
            kept.push_back({cursor, start, destination});
            destination += start - cursor;
        }
        cursor = end;
    }
    if (cursor < duration) kept.push_back({cursor, duration, destination});
    if (kept.empty()) throw MediaError{"Keep at least part of the video before exporting", E_INVALIDARG};
    return kept;
}

void writeSample(IMFSinkWriter* writer, DWORD stream, IMFSample* sample, LONGLONG time, LONGLONG duration) {
    check(sample->SetSampleTime(time), "Could not set the edited timestamp");
    check(sample->SetSampleDuration(duration), "Could not set the edited sample duration");
    check(writer->WriteSample(stream, sample), "Could not write the edited recording");
}

class RecordingExport {
public:
    RecordingExport(RecordingSource& source, const wchar_t* path) : source(source) {
        check(MFCreateSinkWriterFromURL(path, nullptr, nullptr, &writer), "Could not open the export file");
        auto video = mediaType(MFMediaType_Video, MFVideoFormat_H264);
        UINT32 bitrate = source.width >= 960 || source.height >= 960 ? 6500000 : 3500000;
        source.videoType->GetUINT32(MF_MT_AVG_BITRATE, &bitrate);
        check(video->SetUINT32(MF_MT_AVG_BITRATE, std::clamp<UINT32>(bitrate, 500000, 20000000)), "Could not set export video quality");
        check(MFSetAttributeSize(video.Get(), MF_MT_FRAME_SIZE, source.width, source.height), "Could not set export dimensions");
        check(MFSetAttributeRatio(video.Get(), MF_MT_FRAME_RATE, source.rate, source.rateDenominator), "Could not set export frame rate");
        check(MFSetAttributeRatio(video.Get(), MF_MT_PIXEL_ASPECT_RATIO, 1, 1), "Could not set export aspect ratio");
        check(video->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive), "Could not set export scan mode");
        check(writer->AddStream(video.Get(), &videoOut), "Could not create export video track");
        auto nv12 = source.decode(source.video, MFMediaType_Video, MFVideoFormat_NV12);
        check(writer->SetInputMediaType(videoOut, nv12.Get(), nullptr), "Could not configure the export video encoder");
        if (source.audio != NO_STREAM) {
            auto audio = mediaType(MFMediaType_Audio, MFAudioFormat_AAC);
            check(audio->SetUINT32(MF_MT_AUDIO_NUM_CHANNELS, 2), "Could not set export stereo output");
            check(audio->SetUINT32(MF_MT_AUDIO_SAMPLES_PER_SECOND, PCM_RATE), "Could not set export audio rate");
            check(audio->SetUINT32(MF_MT_AUDIO_BITS_PER_SAMPLE, 16), "Could not set export audio bit depth");
            check(audio->SetUINT32(MF_MT_AUDIO_AVG_BYTES_PER_SECOND, 16000), "Could not set export audio quality");
            check(writer->AddStream(audio.Get(), &audioOut), "Could not create the export audio track");
            auto pcm = source.decode(source.audio, MFMediaType_Audio, MFAudioFormat_PCM);
            check(writer->SetInputMediaType(audioOut, pcm.Get(), nullptr), "Could not configure the export audio encoder");
        }
        check(writer->BeginWriting(), "Could not start the export");
    }

    void run(const std::vector<KeptRange>& ranges) {
        size_t videoRange = 0, audioRange = 0;
        bool videoEnded = false, audioEnded = source.audio == NO_STREAM;
        while (!videoEnded || !audioEnded) {
            DWORD stream = NO_STREAM, flags = 0;
            LONGLONG time = 0;
            ComPtr<IMFSample> sample;
            check(source.reader->ReadSample(MF_SOURCE_READER_ANY_STREAM, 0, &stream, &flags, &time, &sample),
                  "Could not decode the recording during export");
            if (sample && stream == source.video) writeVideo(sample.Get(), time, ranges, videoRange);
            else if (sample && stream == source.audio) writeAudio(sample.Get(), time, ranges, audioRange);
            if (flags & MF_SOURCE_READERF_ENDOFSTREAM) {
                if (stream == source.video) videoEnded = true;
                else if (stream == source.audio) audioEnded = true;
                else break;
                if (!videoEnded || !audioEnded) check(source.reader->SetStreamSelection(stream, FALSE), "Could not finish reading a track");
            }
        }
        if (!wroteVideo) throw MediaError{"The remaining ranges contain no video frames", E_INVALIDARG};
        check(writer->Finalize(), "Could not finish the edited MP4");
    }

private:
    RecordingSource& source;
    ComPtr<IMFSinkWriter> writer;
    DWORD videoOut = NO_STREAM, audioOut = NO_STREAM;
    bool wroteVideo = false;

    static size_t firstOverlap(const std::vector<KeptRange>& ranges, size_t& cursor, LONGLONG time) {
        while (cursor < ranges.size() && ranges[cursor].to <= time) cursor++;
        return cursor;
    }

    void writeVideo(IMFSample* sample, LONGLONG time, const std::vector<KeptRange>& ranges, size_t& cursor) {
        LONGLONG duration = 0;
        if (FAILED(sample->GetSampleDuration(&duration)) || duration <= 0) duration = source.frameDuration;
        for (size_t i = firstOverlap(ranges, cursor, time); i < ranges.size() && ranges[i].from < time + duration; i++) {
            const auto& range = ranges[i];
            LONGLONG first = std::max(time, range.from), last = std::min(time + duration, range.to);
            ComPtr<IMFSample> clipped;
            check(MFCreateSample(&clipped), "Could not create the edited video sample");
            DWORD buffers = 0;
            check(sample->GetBufferCount(&buffers), "Could not read video buffers");
            for (DWORD index = 0; index < buffers; index++) {
                ComPtr<IMFMediaBuffer> buffer;
                check(sample->GetBufferByIndex(index, &buffer), "Could not read a video buffer");
                check(clipped->AddBuffer(buffer.Get()), "Could not attach a video buffer");
            }
            writeSample(writer.Get(), videoOut, clipped.Get(), range.destination + first - range.from, last - first);
            wroteVideo = true;
        }
    }

    void writeAudio(IMFSample* sample, LONGLONG time, const std::vector<KeptRange>& ranges, size_t& cursor) {
        ComPtr<IMFMediaBuffer> input;
        check(sample->ConvertToContiguousBuffer(&input), "Could not access decoded audio");
        DWORD inputBytes = 0;
        check(input->GetCurrentLength(&inputBytes), "Could not read decoded audio size");
        LONGLONG sampleFrames = inputBytes / PCM_FRAME_BYTES;
        LONGLONG end = time + sampleFrames * SECOND / PCM_RATE;
        for (size_t i = firstOverlap(ranges, cursor, time); i < ranges.size() && ranges[i].from < end; i++) {
            const auto& range = ranges[i];
            auto indexAt = [time, sampleFrames](LONGLONG point) {
                return std::clamp<LONGLONG>(((point - time) * PCM_RATE + SECOND - 1) / SECOND, 0, sampleFrames);
            };
            LONGLONG first = indexAt(std::max(time, range.from)), last = indexAt(std::min(end, range.to));
            if (last <= first) continue;
            DWORD bytes = static_cast<DWORD>((last - first) * PCM_FRAME_BYTES);
            ComPtr<IMFMediaBuffer> output;
            check(MFCreateMemoryBuffer(bytes, &output), "Could not allocate edited audio");
            BYTE* out = nullptr;
            BYTE* in = nullptr;
            check(output->Lock(&out, nullptr, nullptr), "Could not lock edited audio");
            HRESULT locked = input->Lock(&in, nullptr, nullptr);
            if (SUCCEEDED(locked)) {
                std::memcpy(out, in + first * PCM_FRAME_BYTES, bytes);
                locked = input->Unlock();
            }
            HRESULT unlocked = output->Unlock();
            check(locked, "Could not read edited audio bytes");
            check(unlocked, "Could not unlock edited audio");
            check(output->SetCurrentLength(bytes), "Could not set edited audio size");
            ComPtr<IMFSample> clipped;
            check(MFCreateSample(&clipped), "Could not create the edited audio sample");
            check(clipped->AddBuffer(output.Get()), "Could not attach edited audio");
            LONGLONG start = std::max(range.from, time + first * SECOND / PCM_RATE);
            writeSample(writer.Get(), audioOut, clipped.Get(), range.destination + start - range.from,
                        (last - first) * SECOND / PCM_RATE);
        }
    }
};
}

extern "C" JNIEXPORT jint JNICALL Java_kerneln64_ui_RecordingMedia_apiVersion(JNIEnv*, jclass) {
    return 1;
}

extern "C" JNIEXPORT jlongArray JNICALL Java_kerneln64_ui_RecordingMedia_inspectV1(
        JNIEnv* env, jclass, jstring path) {
    try {
        RecordingSource source(pathFromJava(env, path).c_str(), false);
        jlong info[]{source.duration, source.width, source.height, source.rate, source.rateDenominator};
        jlongArray result = env->NewLongArray(5);
        if (result != nullptr) env->SetLongArrayRegion(result, 0, 5, info);
        return result;
    } catch (const MediaError& error) { report(env, error); }
    catch (const std::bad_alloc&) { report(env, {"Could not allocate recording metadata", E_OUTOFMEMORY}); }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL Java_kerneln64_ui_RecordingMedia_readFrameV1(
        JNIEnv* env, jclass, jstring path, jlong time, jintArray pixels) {
    try {
        RecordingSource source(pathFromJava(env, path).c_str(), true);
        jsize size = static_cast<jsize>(source.width * source.height);
        if (size != env->GetArrayLength(pixels)) throw MediaError{"Preview dimensions changed", E_INVALIDARG};
        auto rgb = source.decode(source.video, MFMediaType_Video, MFVideoFormat_RGB32);
        auto frame = source.seekFrame(time);
        std::vector<jint> decoded(size);
        copyRgbFrame(frame.Get(), rgb.Get(), source.width, source.height, decoded.data());
        env->SetIntArrayRegion(pixels, 0, size, decoded.data());
    } catch (const MediaError& error) { report(env, error); }
    catch (const std::bad_alloc&) { report(env, {"Could not allocate the recording preview", E_OUTOFMEMORY}); }
}

extern "C" JNIEXPORT void JNICALL Java_kerneln64_ui_RecordingMedia_exportEditedV1(
        JNIEnv* env, jclass, jstring input, jstring output, jlongArray deleted) {
    try {
        jsize count = env->GetArrayLength(deleted);
        if (count == 0 || count % 2 != 0) throw MediaError{"Invalid recording cut list", E_INVALIDARG};
        std::vector<jlong> cuts(count);
        env->GetLongArrayRegion(deleted, 0, count, cuts.data());
        if (env->ExceptionCheck()) return;
        RecordingSource source(pathFromJava(env, input).c_str(), false);
        auto ranges = keptRanges(cuts, source.duration);
        RecordingExport exportJob(source, pathFromJava(env, output).c_str());
        exportJob.run(ranges);
    } catch (const MediaError& error) { report(env, error); }
    catch (const std::bad_alloc&) { report(env, {"Could not allocate the recording export", E_OUTOFMEMORY}); }
}

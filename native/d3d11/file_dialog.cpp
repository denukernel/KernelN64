#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <shobjidl.h>
#include <wrl/client.h>
#include <jni.h>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {
void require(HRESULT result, const char* operation) {
    if (FAILED(result)) {
        char message[160];
        sprintf_s(message, "%s failed (HRESULT %08X)", operation, static_cast<unsigned>(result));
        throw std::runtime_error(message);
    }
}

struct Apartment {
    Apartment() { require(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE), "CoInitializeEx"); }
    ~Apartment() { CoUninitialize(); }
};

std::wstring wide(JNIEnv* env, jstring value) {
    if (!value) return {};
    std::wstring result(env->GetStringLength(value), L'\0');
    env->GetStringRegion(value, 0, static_cast<jsize>(result.size()), reinterpret_cast<jchar*>(result.data()));
    if (env->ExceptionCheck()) throw std::runtime_error("Could not read dialog text");
    return result;
}

jobjectArray toPaths(JNIEnv* env, const std::vector<ComPtr<IShellItem>>& items) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (!stringClass) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(items.size()), stringClass, nullptr);
    if (!result) return nullptr;
    for (jsize index = 0; index < static_cast<jsize>(items.size()); ++index) {
        PWSTR rawPath = nullptr;
        require(items[index]->GetDisplayName(SIGDN_FILESYSPATH, &rawPath), "GetDisplayName");
        std::unique_ptr<wchar_t, decltype(&CoTaskMemFree)> path(rawPath, CoTaskMemFree);
        jstring text = env->NewString(reinterpret_cast<const jchar*>(path.get()), static_cast<jsize>(wcslen(path.get())));
        if (!text) return nullptr;
        env->SetObjectArrayElement(result, index, text);
        env->DeleteLocalRef(text);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}
}

extern "C" JNIEXPORT jobjectArray JNICALL Java_kerneln64_ui_NativeFileChooser_chooseWindows(
        JNIEnv* env, jclass, jlong owner, jboolean save, jboolean folders, jboolean multiple, jstring title,
        jstring approveButton, jstring directory, jstring filename, jobjectArray filters, jint filterIndex,
        jstring checkboxText, jbooleanArray checked) {
    try {
        Apartment apartment;
        ComPtr<IFileDialog> dialog;
        const CLSID& kind = save ? CLSID_FileSaveDialog : CLSID_FileOpenDialog;
        require(CoCreateInstance(kind, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&dialog)), "Create file dialog");
        DWORD options = 0;
        require(dialog->GetOptions(&options), "GetOptions");
        options |= FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR;
        if (folders) options |= FOS_PICKFOLDERS;
        if (!save && multiple) options |= FOS_ALLOWMULTISELECT;
        // The calling tools handle replacement confirmation after applying their file extensions.
        if (save) options &= ~FOS_OVERWRITEPROMPT;
        require(dialog->SetOptions(options), "SetOptions");
        if (title) require(dialog->SetTitle(wide(env, title).c_str()), "SetTitle");
        if (approveButton) require(dialog->SetOkButtonLabel(wide(env, approveButton).c_str()), "SetOkButtonLabel");
        if (filename) require(dialog->SetFileName(wide(env, filename).c_str()), "SetFileName");
        if (directory) {
            ComPtr<IShellItem> folder;
            if (SUCCEEDED(SHCreateItemFromParsingName(wide(env, directory).c_str(), nullptr, IID_PPV_ARGS(&folder)))) {
                require(dialog->SetFolder(folder.Get()), "SetFolder");
            }
        }

        std::vector<std::wstring> labels;
        std::vector<COMDLG_FILTERSPEC> specs;
        if (!folders) {
            jsize count = env->GetArrayLength(filters);
            for (jsize index = 0; index < count; ++index) {
                auto value = static_cast<jstring>(env->GetObjectArrayElement(filters, index));
                labels.push_back(wide(env, value));
                env->DeleteLocalRef(value);
            }
            for (size_t index = 0; index + 1 < labels.size(); index += 2) {
                specs.push_back({labels[index].c_str(), labels[index + 1].c_str()});
            }
            if (!specs.empty()) {
                require(dialog->SetFileTypes(static_cast<UINT>(specs.size()), specs.data()), "SetFileTypes");
                require(dialog->SetFileTypeIndex(static_cast<UINT>(filterIndex)), "SetFileTypeIndex");
            }
        }

        constexpr DWORD checkboxId = 1;
        ComPtr<IFileDialogCustomize> customize;
        jboolean selected = JNI_FALSE;
        if (checkboxText) {
            env->GetBooleanArrayRegion(checked, 0, 1, &selected);
            require(dialog.As(&customize), "Get file dialog controls");
            require(customize->AddCheckButton(checkboxId, wide(env, checkboxText).c_str(), selected), "AddCheckButton");
        }

        HRESULT result = dialog->Show(reinterpret_cast<HWND>(owner));
        if (result == HRESULT_FROM_WIN32(ERROR_CANCELLED)) return nullptr;
        require(result, "Show file dialog");
        if (customize) {
            BOOL value = FALSE;
            require(customize->GetCheckButtonState(checkboxId, &value), "GetCheckButtonState");
            selected = value ? JNI_TRUE : JNI_FALSE;
            env->SetBooleanArrayRegion(checked, 0, 1, &selected);
        }

        std::vector<ComPtr<IShellItem>> selection;
        if (!save && multiple) {
            ComPtr<IFileOpenDialog> open;
            ComPtr<IShellItemArray> results;
            require(dialog.As(&open), "Get open dialog");
            require(open->GetResults(&results), "GetResults");
            DWORD count = 0;
            require(results->GetCount(&count), "GetCount");
            for (DWORD index = 0; index < count; ++index) {
                ComPtr<IShellItem> item;
                require(results->GetItemAt(index, &item), "GetItemAt");
                selection.push_back(item);
            }
        } else {
            ComPtr<IShellItem> item;
            require(dialog->GetResult(&item), "GetResult");
            selection.push_back(item);
        }
        return selection.empty() ? nullptr : toPaths(env, selection);
    } catch (const std::exception& error) {
        if (!env->ExceptionCheck()) {
            jclass exception = env->FindClass("java/io/IOException");
            if (exception) env->ThrowNew(exception, error.what());
        }
        return nullptr;
    }
}

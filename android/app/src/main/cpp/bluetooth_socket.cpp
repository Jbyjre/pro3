#include <jni.h>
#include <pthread.h>
#include <array>
#include <string>

static JavaVM* gVm = nullptr;

template<size_t N>
constexpr auto encryptString(const char (&str)[N], char key) {
    std::array<char, N> encrypted{};
    for (size_t i = 0; i < N; i++) {
        encrypted[i] = str[i] ^ key;
    }
    return encrypted;
}

template<size_t N>
static std::string decryptString(const std::array<char, N>& encrypted, char key) {
    std::string result(N - 1, '\0');
    for (size_t i = 0; i < N - 1; i++) {
        result[i] = encrypted[i] ^ key;
    }
    return result;
}

#define ENC(str) encryptString(str, 0x47)
#define DEC(arr) decryptString(arr, 0x47).c_str()

__attribute__((visibility("hidden")))
static JavaVM* getVm() { return gVm; }

__attribute__((visibility("default")))
JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* reserved) {
    gVm = vm;

    auto fn = [](void*) -> void* {
        constexpr auto c1 = ENC("dalvik/system/VMRuntime");
        constexpr auto c2 = ENC("getRuntime");
        constexpr auto c3 = ENC("()Ldalvik/system/VMRuntime;");
        constexpr auto c4 = ENC("setHiddenApiExemptions");
        constexpr auto c5 = ENC("([Ljava/lang/String;)V");
        constexpr auto c6 = ENC("java/lang/String");
        constexpr auto c7 = ENC("Landroid/bluetooth/BluetoothSocket;");
        constexpr auto c8 = ENC("Landroid/bluetooth/BluetoothDevice;");
        // Glint: the overlays use the platform's per-shape background blur (the same one
        // the notification shade uses). It lives on these non-SDK classes.
        constexpr auto c9 = ENC("Landroid/view/ViewRootImpl;");
        constexpr auto c10 = ENC("Lcom/android/internal/graphics/drawable/BackgroundBlurDrawable;");

        JNIEnv* env = nullptr;
        if (getVm() == nullptr || getVm()->AttachCurrentThread(&env, nullptr) != JNI_OK || env == nullptr) {
            return nullptr;
        }
        auto clearAndDetach = [&]() -> void* {
            if (env->ExceptionCheck()) env->ExceptionClear();
            getVm()->DetachCurrentThread();
            return nullptr;
        };

        jclass vmRuntime = env->FindClass(DEC(c1));
        if (env->ExceptionCheck() || vmRuntime == nullptr) return clearAndDetach();
        jmethodID getRuntime = env->GetStaticMethodID(vmRuntime, DEC(c2), DEC(c3));
        if (env->ExceptionCheck() || getRuntime == nullptr) return clearAndDetach();
        jmethodID setExemptions = env->GetMethodID(vmRuntime, DEC(c4), DEC(c5));
        if (env->ExceptionCheck() || setExemptions == nullptr) return clearAndDetach();

        jobject runtime = env->CallStaticObjectMethod(vmRuntime, getRuntime);
        if (env->ExceptionCheck() || runtime == nullptr) return clearAndDetach();
        jclass stringClass = env->FindClass(DEC(c6));
        if (env->ExceptionCheck() || stringClass == nullptr) return clearAndDetach();
        jobjectArray prefixes = env->NewObjectArray(4, stringClass, nullptr);
        if (env->ExceptionCheck() || prefixes == nullptr) return clearAndDetach();

        auto setStr = [&](jsize index, const std::string& value) -> bool {
            jstring s = env->NewStringUTF(value.c_str());
            if (env->ExceptionCheck() || s == nullptr) return false;
            env->SetObjectArrayElement(prefixes, index, s);
            env->DeleteLocalRef(s);
            return !env->ExceptionCheck();
        };
        if (!setStr(0, decryptString(c7, 0x47)) ||
            !setStr(1, decryptString(c8, 0x47)) ||
            !setStr(2, decryptString(c9, 0x47)) ||
            !setStr(3, decryptString(c10, 0x47))) {
            return clearAndDetach();
        }

        env->CallVoidMethod(runtime, setExemptions, prefixes);
        return clearAndDetach();
    };

    pthread_t t;
    if (pthread_create(&t, nullptr, fn, nullptr) == 0) {
        pthread_join(t, nullptr);
    }
    return JNI_VERSION_1_6;
}

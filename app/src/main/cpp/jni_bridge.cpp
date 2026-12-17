#include <jni.h>

namespace nd { const char* version(); }

extern "C" JNIEXPORT jstring JNICALL
Java_com_needledrop_ui_MainActivity_coreVersion(JNIEnv* env, jclass) {
    return env->NewStringUTF(nd::version());
}

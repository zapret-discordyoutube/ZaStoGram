#ifndef TGNET_PATHTEST_JNI_H
#define TGNET_PATHTEST_JNI_H

#include <jni.h>

namespace tgnet {
namespace pathtest {

// Registers org.telegram.zastogram.pathtest.PathTestNative (called once from JNI_OnLoad).
bool RegisterPathTestJni(JNIEnv *env);

} // namespace pathtest
} // namespace tgnet

#endif

/* SPDX-License-Identifier: Apache-2.0
 *
 * Copyright © 2017-2021 Jason A. Donenfeld <Jason@zx2c4.com>. All Rights Reserved.
 */

#include <jni.h>
#include <stdlib.h>
#include <string.h>

struct go_string { const char *str; long n; };
extern int wgTurnOn(struct go_string ifname, int tun_fd, struct go_string settings);
extern void wgTurnOff(int handle);
extern int wgGetSocketV4(int handle);
extern int wgGetSocketV6(int handle);
extern char *wgGetConfig(int handle);
extern char *wgVersion();
extern char *wgScionBootstrap(struct go_string configDir, struct go_string bootstrapURL);
extern char *wgInitScion(int handle, struct go_string configDir, struct go_string interfaceName);
extern char *wgInitScionWithBootstrapRetry(
        int handle,
        struct go_string configDir,
        struct go_string interfaceName,
        struct go_string bootstrapURL,
        struct go_string localIPv4,
        struct go_string localIPv6,
        struct go_string logLevel,
        struct go_string logComponents,
        int logFullTopology,
        int logPacketBytes,
        int logPathBytes,
        int logInternalStructs,
        struct go_string bootstrapTrustJson
);
extern char *wgGetScionStatus(int handle);
extern char *wgGetSCIONInfo(int handle);
extern char *wgGetFlows(int handle);
extern char *wgGetFlowPaths(int handle, long long flowId);
extern char *wgSetFlowPathOverride(int handle, long long flowId, struct go_string fingerprint);
extern char *wgClearFlowPathOverride(int handle, long long flowId);
extern int wgSetNewFlowEventsEnabled(int handle, int enabled);
extern char *wgWaitNewFlows(int handle, int timeoutMs, int maxEvents);
extern char *wgReloadPolicy(int handle, struct go_string policyJSON);
extern void wgSetCoreLogLevel(int level);

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgInitScionWithBootstrapRetry(
        JNIEnv *env,
        jclass c,
        jint handle,
        jstring configDir,
        jstring interfaceName,
        jstring bootstrapURL,
        jstring localIPv4,
        jstring localIPv6,
        jstring logLevel,
        jstring logComponents,
        jboolean logFullTopology,
        jboolean logPacketBytes,
        jboolean logPathBytes,
        jboolean logInternalStructs,
        jstring bootstrapTrustJson)
{
    const char *configDir_str = (*env)->GetStringUTFChars(env, configDir, 0);
    size_t configDir_len = (*env)->GetStringUTFLength(env, configDir);

    const char *interfaceName_str = (*env)->GetStringUTFChars(env, interfaceName, 0);
    size_t interfaceName_len = (*env)->GetStringUTFLength(env, interfaceName);

    const char *bootstrapURL_str = (*env)->GetStringUTFChars(env, bootstrapURL, 0);
    size_t bootstrapURL_len = (*env)->GetStringUTFLength(env, bootstrapURL);

    const char *localIPv4_str = (*env)->GetStringUTFChars(env, localIPv4, 0);
    size_t localIPv4_len = (*env)->GetStringUTFLength(env, localIPv4);

    const char *localIPv6_str = (*env)->GetStringUTFChars(env, localIPv6, 0);
    size_t localIPv6_len = (*env)->GetStringUTFLength(env, localIPv6);

    const char *logLevel_str = (*env)->GetStringUTFChars(env, logLevel, 0);
    size_t logLevel_len = (*env)->GetStringUTFLength(env, logLevel);

    const char *logComponents_str = (*env)->GetStringUTFChars(env, logComponents, 0);
    size_t logComponents_len = (*env)->GetStringUTFLength(env, logComponents);

    const char *bootstrapTrust_str = (*env)->GetStringUTFChars(env, bootstrapTrustJson, 0);
    size_t bootstrapTrust_len = (*env)->GetStringUTFLength(env, bootstrapTrustJson);

    char *result = wgInitScionWithBootstrapRetry(
            handle,
            (struct go_string){
                    .str = configDir_str,
                    .n = configDir_len
            },
            (struct go_string){
                    .str = interfaceName_str,
                    .n = interfaceName_len
            },
            (struct go_string){
                    .str = bootstrapURL_str,
                    .n = bootstrapURL_len
            },
            (struct go_string){
                    .str = localIPv4_str,
                    .n = localIPv4_len
            },
            (struct go_string){
                    .str = localIPv6_str,
                    .n = localIPv6_len
            },
            (struct go_string){
                    .str = logLevel_str,
                    .n = logLevel_len
            },
            (struct go_string){
                    .str = logComponents_str,
                    .n = logComponents_len
            },
            logFullTopology ? 1 : 0,
            logPacketBytes ? 1 : 0,
            logPathBytes ? 1 : 0,
            logInternalStructs ? 1 : 0,
            (struct go_string){.str = bootstrapTrust_str, .n = bootstrapTrust_len});
    (*env)->ReleaseStringUTFChars(env, bootstrapTrustJson, bootstrapTrust_str);

    (*env)->ReleaseStringUTFChars(env, configDir, configDir_str);
    (*env)->ReleaseStringUTFChars(env, interfaceName, interfaceName_str);
    (*env)->ReleaseStringUTFChars(env, bootstrapURL, bootstrapURL_str);
    (*env)->ReleaseStringUTFChars(env, localIPv4, localIPv4_str);
    (*env)->ReleaseStringUTFChars(env, localIPv6, localIPv6_str);
    (*env)->ReleaseStringUTFChars(env, logLevel, logLevel_str);
    (*env)->ReleaseStringUTFChars(env, logComponents, logComponents_str);

    if (!result)
        return NULL;

    jstring ret = (*env)->NewStringUTF(env, result);
    free(result);
    return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgScionBootstrap(JNIEnv *env, jclass c, jstring configDir, jstring bootstrapURL)
{
    const char *configDir_str = (*env)->GetStringUTFChars(env, configDir, 0);
    size_t configDir_len = (*env)->GetStringUTFLength(env, configDir);
    const char *bootstrapURL_str = (*env)->GetStringUTFChars(env, bootstrapURL, 0);
    size_t bootstrapURL_len = (*env)->GetStringUTFLength(env, bootstrapURL);
    char *result = wgScionBootstrap((struct go_string){
            .str = configDir_str,
            .n = configDir_len
    }, (struct go_string){
            .str = bootstrapURL_str,
            .n = bootstrapURL_len
    });
    (*env)->ReleaseStringUTFChars(env, configDir, configDir_str);
    (*env)->ReleaseStringUTFChars(env, bootstrapURL, bootstrapURL_str);
    if (!result)
        return NULL;
    jstring ret = (*env)->NewStringUTF(env, result);
    free(result);
    return ret;
}
JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgInitScion(JNIEnv *env, jclass c, jint handle, jstring configDir, jstring interfaceName)
{
    const char *configDir_str = (*env)->GetStringUTFChars(env, configDir, 0);
    size_t configDir_len = (*env)->GetStringUTFLength(env, configDir);
    const char *interfaceName_str = (*env)->GetStringUTFChars(env, interfaceName, 0);
    size_t interfaceName_len = (*env)->GetStringUTFLength(env, interfaceName);
    char *result = wgInitScion(handle, (struct go_string){
            .str = configDir_str,
            .n = configDir_len
    }, (struct go_string){
            .str = interfaceName_str,
            .n = interfaceName_len
    });
    (*env)->ReleaseStringUTFChars(env, configDir, configDir_str);
    (*env)->ReleaseStringUTFChars(env, interfaceName, interfaceName_str);
    if (!result)
        return NULL;
    jstring ret = (*env)->NewStringUTF(env, result);
    free(result);
    return ret;
}
JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetScionStatus(JNIEnv *env, jclass c, jint handle)
{
    char *result = wgGetScionStatus(handle);
    if (!result)
        return NULL;
    jstring ret = (*env)->NewStringUTF(env, result);
    free(result);
    return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetSCIONInfo(JNIEnv *env, jclass c, jint handle)
{
	char *result = wgGetSCIONInfo(handle);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetFlows(JNIEnv *env, jclass c, jint handle)
{
	char *result = wgGetFlows(handle);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetFlowPaths(JNIEnv *env, jclass c, jint handle, jlong flowId)
{
	char *result = wgGetFlowPaths(handle, (long long)flowId);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgSetFlowPathOverride(JNIEnv *env, jclass c, jint handle, jlong flowId, jstring fingerprint)
{
	const char *fingerprint_str = (*env)->GetStringUTFChars(env, fingerprint, 0);
	size_t fingerprint_len = (*env)->GetStringUTFLength(env, fingerprint);
	char *result = wgSetFlowPathOverride(handle, (long long)flowId, (struct go_string){
		.str = fingerprint_str,
		.n = fingerprint_len
	});
	(*env)->ReleaseStringUTFChars(env, fingerprint, fingerprint_str);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgClearFlowPathOverride(JNIEnv *env, jclass c, jint handle, jlong flowId)
{
	char *result = wgClearFlowPathOverride(handle, (long long)flowId);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jint JNICALL Java_com_wireguard_android_backend_GoBackend_wgSetNewFlowEventsEnabled(JNIEnv *env, jclass c, jint handle, jboolean enabled)
{
	return wgSetNewFlowEventsEnabled(handle, enabled ? 1 : 0);
}

/* Blocks in Go until new flows exist or the timeout expires; call from a worker thread only. */
JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgWaitNewFlows(JNIEnv *env, jclass c, jint handle, jint timeoutMs, jint maxEvents)
{
	char *result = wgWaitNewFlows(handle, timeoutMs, maxEvents);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgReloadPolicy(JNIEnv *env, jclass c, jint handle, jstring policyJSON)
{
	const char *policyJSON_str = policyJSON ? (*env)->GetStringUTFChars(env, policyJSON, 0) : "";
	size_t policyJSON_len = policyJSON ? (*env)->GetStringUTFLength(env, policyJSON) : 0;
	char *result = wgReloadPolicy(handle, (struct go_string){
		.str = policyJSON_str,
		.n = policyJSON_len
	});
	if (policyJSON)
		(*env)->ReleaseStringUTFChars(env, policyJSON, policyJSON_str);
	if (!result)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, result);
	free(result);
	return ret;
}

JNIEXPORT jint JNICALL Java_com_wireguard_android_backend_GoBackend_wgTurnOn(JNIEnv *env, jclass c, jstring ifname, jint tun_fd, jstring settings)
{
	const char *ifname_str = (*env)->GetStringUTFChars(env, ifname, 0);
	size_t ifname_len = (*env)->GetStringUTFLength(env, ifname);
	const char *settings_str = (*env)->GetStringUTFChars(env, settings, 0);
	size_t settings_len = (*env)->GetStringUTFLength(env, settings);
	int ret = wgTurnOn((struct go_string){
		.str = ifname_str,
		.n = ifname_len
	}, tun_fd, (struct go_string){
		.str = settings_str,
		.n = settings_len
	});
	(*env)->ReleaseStringUTFChars(env, ifname, ifname_str);
	(*env)->ReleaseStringUTFChars(env, settings, settings_str);
	return ret;
}

JNIEXPORT void JNICALL Java_com_wireguard_android_backend_GoBackend_wgTurnOff(JNIEnv *env, jclass c, jint handle)
{
	wgTurnOff(handle);
}

JNIEXPORT jint JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetSocketV4(JNIEnv *env, jclass c, jint handle)
{
	return wgGetSocketV4(handle);
}

JNIEXPORT jint JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetSocketV6(JNIEnv *env, jclass c, jint handle)
{
	return wgGetSocketV6(handle);
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgGetConfig(JNIEnv *env, jclass c, jint handle)
{
	jstring ret;
	char *config = wgGetConfig(handle);
	if (!config)
		return NULL;
	ret = (*env)->NewStringUTF(env, config);
	free(config);
	return ret;
}

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgVersion(JNIEnv *env, jclass c)
{
	jstring ret;
	char *version = wgVersion();
	if (!version)
		return NULL;
	ret = (*env)->NewStringUTF(env, version);
	free(version);
	return ret;
}

JNIEXPORT void JNICALL Java_com_wireguard_android_backend_GoBackend_wgSetCoreLogLevel(JNIEnv *env, jclass c, jint level)
{
	wgSetCoreLogLevel(level);
}

extern char *wgScionTestBridge(struct go_string inputPath);

JNIEXPORT jstring JNICALL Java_com_wireguard_android_backend_GoBackend_wgScionTestBridge(JNIEnv *env, jclass c, jstring inputPath)
{
	const char *inputPath_str = (*env)->GetStringUTFChars(env, inputPath, 0);
	size_t inputPath_len = (*env)->GetStringUTFLength(env, inputPath);
	char *out_str = wgScionTestBridge((struct go_string){
		.str = inputPath_str,
		.n = inputPath_len
	});
	(*env)->ReleaseStringUTFChars(env, inputPath, inputPath_str);
	
	if (!out_str)
		return NULL;
	jstring ret = (*env)->NewStringUTF(env, out_str);
	free(out_str);
	return ret;
}

extern void wgSetMockMode(int enabled, struct go_string scenario);

JNIEXPORT void JNICALL Java_com_wireguard_android_backend_GoBackend_wgSetMockMode(JNIEnv *env, jclass c, jboolean enabled, jstring scenario)
{
	const char *scenario_str = scenario ? (*env)->GetStringUTFChars(env, scenario, 0) : "";
	size_t scenario_len = scenario ? (*env)->GetStringUTFLength(env, scenario) : 0;
	wgSetMockMode(enabled ? 1 : 0, (struct go_string){
		.str = scenario_str,
		.n = scenario_len
	});
	if (scenario)
		(*env)->ReleaseStringUTFChars(env, scenario, scenario_str);
}


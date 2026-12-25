LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := audioflowlame
LOCAL_C_INCLUDES := $(LOCAL_PATH)/lame
LOCAL_CFLAGS := -O3 -DHAVE_CONFIG_H -DSTDC_HEADERS -DHAVE_MPGLIB=0 -w
LOCAL_SRC_FILES := $(filter-out lame/vector/xmm_quantize_sub.c,$(addprefix lame/,$(notdir $(wildcard $(LOCAL_PATH)/lame/*.c)))) mp3jni.c
LOCAL_LDLIBS := -llog -lm
include $(BUILD_SHARED_LIBRARY)

#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>
#include <gutenprint/gutenprint.h>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "GutenprintBridge", __VA_ARGS__)

typedef struct {
    stp_image_t base;
    int width;
    int height;
    const unsigned char *rgb;
} MemImage;

static int stp_initialized = 0;

static void img_init(stp_image_t *image) { (void)image; }
static void img_reset(stp_image_t *image) { (void)image; }
static const char *img_appname(stp_image_t *image) {
    (void)image;
    return "CleanPrint";
}
static int img_width(stp_image_t *image) { return ((MemImage *)image)->width; }
static int img_height(stp_image_t *image) { return ((MemImage *)image)->height; }

static stp_image_status_t img_get_row(stp_image_t *image, unsigned char *data, size_t byte_limit, int row) {
    MemImage *mi = (MemImage *)image;
    if (row < 0 || row >= mi->height) return STP_IMAGE_STATUS_ABORT;
    size_t row_bytes = (size_t)mi->width * 3;
    if (byte_limit < row_bytes) return STP_IMAGE_STATUS_ABORT;
    memcpy(data, mi->rgb + ((size_t)row * row_bytes), row_bytes);
    return STP_IMAGE_STATUS_OK;
}

static void write_to_file(void *file, const char *buf, size_t bytes) {
    FILE *fp = (FILE *)file;
    if (fp && bytes > 0) fwrite(buf, 1, bytes, fp);
}

static void err_to_log(void *file, const char *buf, size_t bytes) {
    (void)file;
    if (buf && bytes > 0) LOGE("%.*s", (int)bytes, buf);
}

JNIEXPORT jint JNICALL
Java_com_cleanprint_app_GutenprintBridge_nativeInit(JNIEnv *env, jclass clazz, jstring jXmlDir) {
    (void)clazz;
    if (stp_initialized) return 0;
    const char *xmlDir = (*env)->GetStringUTFChars(env, jXmlDir, NULL);
    if (xmlDir && xmlDir[0] != '\0') {
        setenv("STP_DATA_PATH", xmlDir, 1);
    }
    stp_init();
    if (xmlDir) (*env)->ReleaseStringUTFChars(env, jXmlDir, xmlDir);
    stp_initialized = 1;
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_cleanprint_app_GutenprintBridge_nativeRenderToFile(
    JNIEnv *env,
    jclass clazz,
    jstring jDriver,
    jbyteArray jRgb24,
    jint imgW,
    jint imgH,
    jboolean grayscale,
    jstring jOutPath
) {
    (void)clazz;
    if (!stp_initialized) {
        return (*env)->NewStringUTF(env, "ERR:Gutenprint not initialized");
    }

    const char *driver = (*env)->GetStringUTFChars(env, jDriver, NULL);
    const char *outPath = (*env)->GetStringUTFChars(env, jOutPath, NULL);

    const stp_printer_t *printer = stp_get_printer_by_driver(driver);
    if (!printer) {
        printer = stp_get_printer_by_driver("bjc-PIXMA-G2000");
    }
    if (!printer) {
        (*env)->ReleaseStringUTFChars(env, jDriver, driver);
        (*env)->ReleaseStringUTFChars(env, jOutPath, outPath);
        return (*env)->NewStringUTF(env, "ERR:Printer driver not found in Gutenprint XML");
    }

    FILE *fp = fopen(outPath, "wb");
    if (!fp) {
        (*env)->ReleaseStringUTFChars(env, jDriver, driver);
        (*env)->ReleaseStringUTFChars(env, jOutPath, outPath);
        return (*env)->NewStringUTF(env, "ERR:Cannot open output file");
    }

    jbyte *rgbBytes = (*env)->GetByteArrayElements(env, jRgb24, NULL);
    MemImage memImg;
    memset(&memImg, 0, sizeof(memImg));
    memImg.base.init = img_init;
    memImg.base.reset = img_reset;
    memImg.base.width = img_width;
    memImg.base.height = img_height;
    memImg.base.get_row = img_get_row;
    memImg.base.get_appname = img_appname;
    memImg.width = imgW;
    memImg.height = imgH;
    memImg.rgb = (const unsigned char *)rgbBytes;

    stp_vars_t *v = stp_vars_create_copy(stp_printer_get_defaults(printer));
    stp_set_outfunc(v, write_to_file);
    stp_set_errfunc(v, err_to_log);
    stp_set_outdata(v, fp);
    stp_set_string_parameter(v, "PageSize", "A4");
    stp_set_string_parameter(v, "PrintingMode", grayscale ? "BW" : "Color");

    int left = 0, top = 0, right = 0, bottom = 0;
    stp_get_imageable_area(v, &left, &right, &bottom, &top);
    int areaW = right - left;
    int areaH = bottom - top;
    if (areaW <= 0) areaW = 576;
    if (areaH <= 0) areaH = 820;

    // Fit image proportionally inside A4 printable bounds (1/72" points)
    double scaleX = (double)areaW / (double)imgW;
    double scaleY = (double)areaH / (double)imgH;
    double scale = scaleX < scaleY ? scaleX : scaleY;
    int drawW = (int)(imgW * scale);
    int drawH = (int)(imgH * scale);
    if (drawW < 1) drawW = 1;
    if (drawH < 1) drawH = 1;

    stp_set_width(v, drawW);
    stp_set_height(v, drawH);
    stp_set_left(v, left + (areaW - drawW) / 2);
    stp_set_top(v, top + (areaH - drawH) / 2);

    stp_merge_printvars(v, stp_printer_get_defaults(printer));

    const char *statusMsg = "OK";
    if (!stp_verify(v)) {
        statusMsg = "ERR:stp_verify failed";
    } else if (!stp_start_job(v, &memImg.base)) {
        statusMsg = "ERR:stp_start_job failed";
    } else {
        if (!stp_print(v, &memImg.base)) {
            statusMsg = "ERR:stp_print failed";
        }
        stp_end_job(v, &memImg.base);
    }

    stp_vars_destroy(v);
    fclose(fp);
    (*env)->ReleaseByteArrayElements(env, jRgb24, rgbBytes, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, jDriver, driver);
    (*env)->ReleaseStringUTFChars(env, jOutPath, outPath);
    return (*env)->NewStringUTF(env, statusMsg);
}

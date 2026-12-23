#define _GNU_SOURCE
#include <jni.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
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

typedef struct {
    FILE *fp;
    size_t bytes_written;
} OutCtx;

typedef struct {
    char msg[512];
    size_t len;
} ErrBuf;

static void write_to_file(void *ctx, const char *buf, size_t bytes) {
    OutCtx *oc = (OutCtx *)ctx;
    if (oc && oc->fp && buf && bytes > 0) {
        oc->bytes_written += fwrite(buf, 1, bytes, oc->fp);
    }
}

static void err_to_log(void *ctx, const char *buf, size_t bytes) {
    if (buf && bytes > 0) {
        LOGE("%.*s", (int)bytes, buf);
        ErrBuf *eb = (ErrBuf *)ctx;
        if (eb && eb->len < sizeof(eb->msg) - 1) {
            size_t avail = sizeof(eb->msg) - 1 - eb->len;
            size_t copy = bytes < avail ? bytes : avail;
            memcpy(eb->msg + eb->len, buf, copy);
            eb->len += copy;
            eb->msg[eb->len] = '\0';
        }
    }
}

static void fill_mandatory_defaults(stp_vars_t *v) {
    stp_parameter_list_t params = stp_get_parameter_list(v);
    int count = stp_parameter_list_count(params);
    for (int i = 0; i < count; i++) {
        const stp_parameter_t *p = stp_parameter_list_param(params, i);
        stp_parameter_t desc;
        stp_describe_parameter(v, p->name, &desc);
        if (desc.is_active && desc.is_mandatory) {
            switch (desc.p_type) {
                case STP_PARAMETER_TYPE_STRING_LIST:
                    if (!stp_check_string_parameter(v, p->name, STP_PARAMETER_ACTIVE)) {
                        const char *def = desc.deflt.str;
                        if ((!def || !def[0]) && desc.bounds.str && stp_string_list_count(desc.bounds.str) > 0) {
                            def = stp_string_list_param(desc.bounds.str, 0)->name;
                        }
                        if (def && def[0]) {
                            stp_set_string_parameter(v, p->name, def);
                        }
                    }
                    break;
                case STP_PARAMETER_TYPE_DOUBLE:
                    if (!stp_check_float_parameter(v, p->name, STP_PARAMETER_ACTIVE)) {
                        stp_set_float_parameter(v, p->name, desc.deflt.dbl);
                    }
                    break;
                case STP_PARAMETER_TYPE_INT:
                    if (!stp_check_int_parameter(v, p->name, STP_PARAMETER_ACTIVE)) {
                        stp_set_int_parameter(v, p->name, desc.deflt.integer);
                    }
                    break;
                case STP_PARAMETER_TYPE_DIMENSION:
                    if (!stp_check_dimension_parameter(v, p->name, STP_PARAMETER_ACTIVE)) {
                        stp_set_dimension_parameter(v, p->name, desc.deflt.dimension);
                    }
                    break;
                case STP_PARAMETER_TYPE_BOOLEAN:
                    if (!stp_check_boolean_parameter(v, p->name, STP_PARAMETER_ACTIVE)) {
                        stp_set_boolean_parameter(v, p->name, desc.deflt.boolean);
                    }
                    break;
                default:
                    break;
            }
        }
        stp_parameter_description_destroy(&desc);
    }
    stp_parameter_list_destroy(params);
}

static void apply_matching_string_param(stp_vars_t *v, const char *paramName, const char *wanted) {
    if (!wanted || !wanted[0]) return;
    stp_parameter_t desc;
    stp_describe_parameter(v, paramName, &desc);
    if (desc.is_active && desc.p_type == STP_PARAMETER_TYPE_STRING_LIST && desc.bounds.str) {
        int n = stp_string_list_count(desc.bounds.str);
        const char *matched = NULL;
        for (int i = 0; i < n; i++) {
            const stp_param_string_t *opt = stp_string_list_param(desc.bounds.str, i);
            if (strcasecmp(opt->name, wanted) == 0) {
                matched = opt->name;
                break;
            }
            if (!matched && (strcasestr(opt->name, wanted) != NULL || (opt->text && strcasestr(opt->text, wanted) != NULL))) {
                matched = opt->name;
            }
        }
        if (matched) {
            stp_set_string_parameter(v, paramName, matched);
        }
    }
    stp_parameter_description_destroy(&desc);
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
    jstring jPageSize,
    jstring jMediaType,
    jstring jOutPath
) {
    (void)clazz;
    if (!stp_initialized) {
        return (*env)->NewStringUTF(env, "ERR:Gutenprint not initialized");
    }

    const char *driver = (*env)->GetStringUTFChars(env, jDriver, NULL);
    const char *pageSize = (*env)->GetStringUTFChars(env, jPageSize, NULL);
    const char *mediaType = (*env)->GetStringUTFChars(env, jMediaType, NULL);
    const char *outPath = (*env)->GetStringUTFChars(env, jOutPath, NULL);

    const stp_printer_t *printer = stp_get_printer_by_driver(driver);
    if (!printer) {
        printer = stp_get_printer_by_driver("bjc-PIXMA-G2000");
    }
    if (!printer) {
        (*env)->ReleaseStringUTFChars(env, jDriver, driver);
        (*env)->ReleaseStringUTFChars(env, jPageSize, pageSize);
        (*env)->ReleaseStringUTFChars(env, jMediaType, mediaType);
        (*env)->ReleaseStringUTFChars(env, jOutPath, outPath);
        return (*env)->NewStringUTF(env, "ERR:Printer driver not found in Gutenprint XML");
    }

    FILE *fp = fopen(outPath, "wb");
    if (!fp) {
        (*env)->ReleaseStringUTFChars(env, jDriver, driver);
        (*env)->ReleaseStringUTFChars(env, jPageSize, pageSize);
        (*env)->ReleaseStringUTFChars(env, jMediaType, mediaType);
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

    OutCtx outCtx;
    outCtx.fp = fp;
    outCtx.bytes_written = 0;

    ErrBuf errBuf;
    memset(&errBuf, 0, sizeof(errBuf));

    stp_vars_t *v = stp_vars_create_copy(stp_printer_get_defaults(printer));
    stp_set_outfunc(v, write_to_file);
    stp_set_errfunc(v, err_to_log);
    stp_set_outdata(v, &outCtx);
    stp_set_errdata(v, &errBuf);

    const char *targetPaper = (pageSize && pageSize[0]) ? pageSize : "A4";
    stp_set_string_parameter(v, "PageSize", targetPaper);
    stp_set_string_parameter(v, "PrintingMode", grayscale ? "BW" : "Color");
    stp_set_string_parameter(v, "InputImageType", "RGB");
    stp_set_string_parameter(v, "ChannelBitDepth", "8");
    stp_set_string_parameter(v, "JobMode", "Job");

    apply_matching_string_param(v, "MediaType", mediaType);

    // Populate all mandatory driver defaults (MediaType, InputSlot, Resolution, DitherAlgorithm, etc.)
    fill_mandatory_defaults(v);
    fill_mandatory_defaults(v);

    stp_dimension_t pageW = 0.0, pageH = 0.0;
    stp_get_media_size(v, &pageW, &pageH);
    if (pageW > 0.0 && pageH > 0.0) {
        stp_set_page_width(v, pageW);
        stp_set_page_height(v, pageH);
    }

    stp_dimension_t left = 0.0, top = 0.0, right = 0.0, bottom = 0.0;
    stp_get_imageable_area(v, &left, &right, &bottom, &top);
    stp_dimension_t areaW = right - left;
    stp_dimension_t areaH = bottom - top;
    if (areaW <= 0.0) areaW = (pageW > 0.0) ? pageW : 576.0;
    if (areaH <= 0.0) areaH = (pageH > 0.0) ? pageH : 820.0;

    // Fit image proportionally inside printable bounds (1/72" points)
    double scaleX = areaW / (double)imgW;
    double scaleY = areaH / (double)imgH;
    double scale = scaleX < scaleY ? scaleX : scaleY;
    stp_dimension_t drawW = (double)imgW * scale;
    stp_dimension_t drawH = (double)imgH * scale;
    if (drawW < 1.0) drawW = 1.0;
    if (drawH < 1.0) drawH = 1.0;

    stp_set_width(v, drawW);
    stp_set_height(v, drawH);
    stp_set_left(v, left + (areaW - drawW) / 2.0);
    stp_set_top(v, top + (areaH - drawH) / 2.0);

    char finalMsg[600];
    if (!stp_verify(v)) {
        snprintf(finalMsg, sizeof(finalMsg), "ERR:stp_verify failed%s%s", errBuf.len ? ": " : "", errBuf.msg);
    } else if (!stp_start_job(v, &memImg.base)) {
        snprintf(finalMsg, sizeof(finalMsg), "ERR:stp_start_job failed%s%s", errBuf.len ? ": " : "", errBuf.msg);
    } else {
        int printOk = stp_print(v, &memImg.base);
        stp_end_job(v, &memImg.base);
        if (!printOk) {
            snprintf(finalMsg, sizeof(finalMsg), "ERR:stp_print failed%s%s", errBuf.len ? ": " : "", errBuf.msg);
        } else if (outCtx.bytes_written == 0) {
            snprintf(
                finalMsg,
                sizeof(finalMsg),
                "ERR:0 bytes (img=%dx%d page=%.0fx%.0f area=%.0fx%.0f draw=%.0fx%.0f %s)",
                imgW, imgH, pageW, pageH, areaW, areaH, drawW, drawH, errBuf.msg
            );
        } else {
            snprintf(finalMsg, sizeof(finalMsg), "OK");
        }
    }

    stp_vars_destroy(v);
    fclose(fp);
    (*env)->ReleaseByteArrayElements(env, jRgb24, rgbBytes, JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, jDriver, driver);
    (*env)->ReleaseStringUTFChars(env, jPageSize, pageSize);
    (*env)->ReleaseStringUTFChars(env, jMediaType, mediaType);
    (*env)->ReleaseStringUTFChars(env, jOutPath, outPath);
    return (*env)->NewStringUTF(env, finalMsg);
}

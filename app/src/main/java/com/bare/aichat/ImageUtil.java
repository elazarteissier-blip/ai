package com.bare.aichat;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** Подготовка фото для ИИ: поворот по EXIF, уменьшение до 1600 px, JPEG 85 %, base64. */
public final class ImageUtil {

    public static final class Result {
        public final String base64;
        public final Bitmap thumb;

        Result(String base64, Bitmap thumb) {
            this.base64 = base64;
            this.thumb = thumb;
        }
    }

    private ImageUtil() {
    }

    public static Result prepare(Context ctx, Uri uri, int maxSide) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("не удалось открыть файл");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("это не картинка");

        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap src;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            src = BitmapFactory.decodeStream(in, null, opts);
        }
        if (src == null) throw new IOException("не удалось декодировать фото");

        int rotation = 0;
        try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
            if (in != null) {
                int o = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
                if (o == ExifInterface.ORIENTATION_ROTATE_90) rotation = 90;
                else if (o == ExifInterface.ORIENTATION_ROTATE_180) rotation = 180;
                else if (o == ExifInterface.ORIENTATION_ROTATE_270) rotation = 270;
            }
        } catch (Exception ignored) {
            // нет EXIF — оставляем как есть
        }

        float scale = Math.min(1f, (float) maxSide / Math.max(src.getWidth(), src.getHeight()));
        Bitmap out = src;
        if (rotation != 0 || scale < 1f) {
            Matrix m = new Matrix();
            m.postScale(scale, scale);
            m.postRotate(rotation);
            out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) src.recycle();
        }

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.JPEG, 85, bos);
        String b64 = Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);

        float ts = 360f / Math.max(out.getWidth(), out.getHeight());
        Bitmap thumb = ts < 1f
                ? Bitmap.createScaledBitmap(out, Math.max(1, Math.round(out.getWidth() * ts)),
                Math.max(1, Math.round(out.getHeight() * ts)), true)
                : out;
        if (thumb != out) out.recycle();
        return new Result(b64, thumb);
    }
}

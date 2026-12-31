package yhjmew.no.ore.ui.utils;


import android.content.Context;
import android.net.Uri;

import com.google.common.io.ByteStreams;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;

import yhjmew.no.ore.ui.R;


public class FileUtils {
    private FileUtils() {
    }

    public static void copyFileWithChannel(File from, File to) throws IOException {
        try (FileInputStream fis = new FileInputStream(from);
             FileOutputStream fos = new FileOutputStream(to);
             FileChannel fisChannel = fis.getChannel();
             FileChannel fosChannel = fos.getChannel()) {
            fisChannel.transferTo(0, fisChannel.size(), fosChannel);
        }
    }

    public static void copyUriToFile(Context context, Uri uri, File to) throws Exception {
        InputStream is;
        try {
            is = context.getContentResolver().openInputStream(uri);
        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_io_open_stream) + uri + "\n" + context.getString(R.string.err_reason_alt) + e.getMessage() + "\n" + context.getString(R.string.err_why_file_gone));
        }

        if (is == null) {
            throw new Exception(context.getString(R.string.err_io_empty_stream) + uri);
        }

        try (InputStream in = is;
             FileOutputStream fos = new FileOutputStream(to)) {
            ByteStreams.copy(in, fos);

        } catch (Exception e) {
            throw new Exception(context.getString(R.string.err_io_copy)
                    + context.getString(R.string.log_source) + uri + "\n"
                    + context.getString(R.string.fmt_target) + to.getAbsolutePath() + "\n"
                    + context.getString(R.string.err_reason) + e.getMessage());
        }
    }

    public static byte[] readFileBytes(File file) {
        try (FileInputStream is = new FileInputStream(file)) {
            return ByteStreams.toByteArray(is);
        } catch (IOException e) {
            return new byte[0];
        }
    }
}

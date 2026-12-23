package app.pinshuffle.extension;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;


/**
 * A temporary testing aid. It notes how pins move through the app, as class names and counts only:
 * no pin, board or account details go into the report.
 */
final class Report {
    private Report() {}

    static void copy(Activity activity) {
        StringBuilder out = new StringBuilder("PIN SHUFFLE REPORT 1.9\nLAST SHUFFLE\n");
        out.append(Board.lastResult).append('\n');
        try {
            Board.describe(activity, out);
        } catch (Throwable t) {
            out.append("failed: ").append(t).append('\n');
        }
        String text = out.length() > 24000 ? out.substring(0, 24000) : out.toString();
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("Pin shuffle report", text));
    }
}

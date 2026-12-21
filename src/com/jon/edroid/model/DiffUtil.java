package com.jon.edroid.model;

import java.util.*;

/** R20 unified diff generation (LCS line diff, 3 lines of context).
 *  Pure Java, JVM-tested. Caps input to keep phone memory sane. */
public final class DiffUtil {
    private DiffUtil() {}
    public static final int MAX_LINES = 4000;

    public static String unified(String oldText, String newText,
                                 String oldName, String newName) {
        String[] a = split(oldText), b = split(newText);
        StringBuilder out = new StringBuilder();
        out.append("--- ").append(oldName).append('\n');
        out.append("+++ ").append(newName).append('\n');
        if (Arrays.equals(a, b)) {
            out.append("(no differences)\n");
            return out.toString();
        }
        if (a.length > MAX_LINES || b.length > MAX_LINES) {
            out.append("(too large to diff: ").append(a.length)
               .append(" vs ").append(b.length).append(" lines)\n");
            return out.toString();
        }
        // LCS lengths
        int[][] lcs = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--)
            for (int j = b.length - 1; j >= 0; j--)
                lcs[i][j] = a[i].equals(b[j])
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
        // Walk into ops: 0=context 1=del 2=add
        List<int[]> ops = new ArrayList<int[]>(); // {type, aIndex, bIndex}
        int i = 0, j = 0;
        while (i < a.length && j < b.length) {
            if (a[i].equals(b[j])) { ops.add(new int[]{0, i, j}); i++; j++; }
            else if (lcs[i + 1][j] >= lcs[i][j + 1]) { ops.add(new int[]{1, i, j}); i++; }
            else { ops.add(new int[]{2, i, j}); j++; }
        }
        while (i < a.length) { ops.add(new int[]{1, i, j}); i++; }
        while (j < b.length) { ops.add(new int[]{2, i, j}); j++; }

        final int ctx = 3;
        int idx = 0;
        while (idx < ops.size()) {
            // find next change
            int first = -1;
            for (int k = idx; k < ops.size(); k++)
                if (ops.get(k)[0] != 0) { first = k; break; }
            if (first < 0) break;
            int start = Math.max(idx, first - ctx);
            int end = first;
            int lastChange = first;
            while (end < ops.size()) {
                if (ops.get(end)[0] != 0) lastChange = end;
                if (end - lastChange > ctx * 2) break;
                end++;
            }
            end = Math.min(ops.size(), lastChange + ctx + 1);
            int aStart = ops.get(start)[1], bStart = ops.get(start)[2];
            int aCount = 0, bCount = 0;
            for (int k = start; k < end; k++) {
                if (ops.get(k)[0] != 2) aCount++;
                if (ops.get(k)[0] != 1) bCount++;
            }
            out.append("@@ -").append(aStart + 1).append(',').append(aCount)
               .append(" +").append(bStart + 1).append(',').append(bCount)
               .append(" @@\n");
            for (int k = start; k < end; k++) {
                int[] op = ops.get(k);
                if (op[0] == 0) out.append(' ').append(a[op[1]]).append('\n');
                else if (op[0] == 1) out.append('-').append(a[op[1]]).append('\n');
                else out.append('+').append(b[op[2]]).append('\n');
            }
            idx = end;
        }
        return out.toString();
    }

    private static String[] split(String text) {
        if (text == null || text.isEmpty()) return new String[0];
        String t = text.replace("\r\n", "\n");
        if (t.endsWith("\n")) t = t.substring(0, t.length() - 1);
        return t.split("\n", -1);
    }

    /** Basic shell sanity check when bash -n is unavailable. */
    public static String basicShellCheck(String script) {
        if (script == null || script.trim().isEmpty()) return "script is empty";
        int singles = 0, doubles = 0;
        for (int i = 0; i < script.length(); i++) {
            char c = script.charAt(i);
            if (c == '\\') { i++; continue; }
            if (c == '\'' && doubles % 2 == 0) singles++;
            if (c == '"' && singles % 2 == 0) doubles++;
        }
        if (singles % 2 != 0) return "unbalanced single quotes";
        if (doubles % 2 != 0) return "unbalanced double quotes";
        return null;
    }
}

/* HOST TEST ONLY: deterministic Android TextUtils.join adapter. SPDX-License-Identifier: GPL-3.0-only */
package android.text;public final class TextUtils{public static String join(CharSequence delimiter,Iterable<?> values){java.util.StringJoiner j=new java.util.StringJoiner(delimiter);for(Object v:values)j.add(String.valueOf(v));return j.toString();}}

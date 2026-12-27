/* HOST TEST ONLY: desktop SQLite/JCE adapter, never included in an Android APK. SPDX-License-Identifier: GPL-3.0-only */
package android.database; public interface Cursor extends AutoCloseable {boolean moveToFirst();boolean moveToNext();String getString(int n);int getInt(int n);long getLong(int n);byte[] getBlob(int n);boolean isNull(int n);void close();}

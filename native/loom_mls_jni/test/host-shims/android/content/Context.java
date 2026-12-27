/* HOST TEST ONLY: desktop SQLite/JCE adapter, never included in an Android APK. SPDX-License-Identifier: GPL-3.0-only */
package android.content; public class Context {private final java.io.File root; public Context(java.io.File r){root=r;} public Context getApplicationContext(){return this;}public java.io.File getNoBackupFilesDir(){return root;}}

# Keep JavaScript interface methods used for blob/data downloads
-keepclassmembers class com.local.chatgptweb.MainActivity$BlobDownloadBridge {
    @android.webkit.JavascriptInterface <methods>;
}

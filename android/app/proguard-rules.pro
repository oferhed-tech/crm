# The CRM page calls these methods through the WebView JavaScript bridge.
-keepclassmembers class com.oferhed.crm.MainActivity$Bridge {
    @android.webkit.JavascriptInterface <methods>;
}

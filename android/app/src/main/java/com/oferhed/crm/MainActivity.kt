package com.oferhed.crm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.os.Message
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * The CRM screen inside the app. Same page as in the browser, plus:
 *  - links to WhatsApp / dialer / Waze / mail open straight in those apps (no Chrome question)
 *  - the microphone works through Android's own speech recognition (Hebrew)
 *  - recording meetings works (microphone permission)
 */
class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private var loadedApp = ""
    private var speech: SpeechRecognizer? = null
    private var listening = false
    private var keepListening = false
    private var pendingWebPermission: PermissionRequest? = null
    private var fileCallback: ValueCallback<Array<android.net.Uri>>? = null
    @Volatile private var trustedPage = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Config.isSet(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
        }
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = true
        }
        web.addJavascriptInterface(Bridge(), "CRMNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val url = req.url.toString()
                // Only the configured CRM origin may load inside the privileged WebView.
                if (isTrustedUrl(url)) return false
                if (Opener.isAllowed(url)) { Opener.open(this@MainActivity, url); return true }
                if (req.url.scheme.equals("https", ignoreCase = true)) {
                    // Ordinary web links go to the browser, without the native bridge.
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, req.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {}
                }
                return true
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                trustedPage = isTrustedUrl(url)
            }
            override fun onPageFinished(view: WebView, url: String) {
                trustedPage = isTrustedUrl(url)
                if (trustedPage) view.evaluateJavascript(SPEECH_POLYFILL, null)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // window.open(...) / target=_blank: open WhatsApp etc. directly, other pages in the browser
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val tmp = WebView(this@MainActivity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                        val url = req.url.toString()
                        if (Opener.isAllowed(url)) Opener.open(this@MainActivity, url)
                        else if (req.url.scheme.equals("https", ignoreCase = true)) {
                            try {
                                startActivity(Intent(Intent.ACTION_VIEW, req.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            } catch (_: Exception) {}
                        }
                        v.destroy(); return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                resultMsg.sendToTarget()
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val audioOnly = request.resources.filter {
                        it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                    }.toTypedArray()
                    if (!isTrustedUrl(request.origin.toString()) || audioOnly.isEmpty()) {
                        request.deny(); return@runOnUiThread
                    }
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(audioOnly)
                    } else {
                        pendingWebPermission = request
                        ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 11)
                    }
                }
            }
            override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<android.net.Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = cb
                return try { startActivityForResult(params.createIntent(), 21); true } catch (e: Exception) { fileCallback = null; false }
            }
        }
        loadScreen()
        Net.flush(this)
        PushService.start(this)
    }

    /** Opens the configured screen, also when the address was set up after this activity started. */
    private fun loadScreen() {
        val app = Config.app(this)
        if (app == loadedApp) return
        loadedApp = app
        web.loadUrl(app)
    }

    override fun onResume() {
        super.onResume()
        loadScreen()
        Net.flush(this)
        PushService.start(this)
        Thread { CalendarSync.sync(applicationContext) }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 21) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        val ok = results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED
        if (code == 11) {
            pendingWebPermission?.let { if (ok) it.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE)) else it.deny() }
            pendingWebPermission = null
        } else if (code == 12 && ok) {
            startListening()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    private fun originOf(url: String): String? {
        val uri = try { Uri.parse(url) } catch (_: Exception) { return null }
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        return "$scheme://$host$port"
    }

    private fun isTrustedUrl(url: String): Boolean {
        val trusted = originOf(Config.app(this)) ?: return false
        return originOf(url) == trusted && trusted.startsWith("https://")
    }

    private fun bridgeAllowed(): Boolean = trustedPage

    // long-press the app's own settings: from the CRM page, call CRMNative.settings()
    private fun openSettings() = startActivity(Intent(this, SetupActivity::class.java))

    /* ---------------- speech recognition (the page's microphone buttons) ---------------- */

    private fun js(type: String, text: String = "", final: Boolean = false) {
        val t = JSONObject.quote(text)
        runOnUiThread { web.evaluateJavascript("window.__crmSpeech && window.__crmSpeech('$type',$t,$final)", null) }
    }

    private fun startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 12); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { js("error", "not-allowed"); js("end"); return }
        if (speech == null) {
            speech = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(p: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(v: Float) {}
                    override fun onBufferReceived(b: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(t: Int, p: Bundle?) {}
                    override fun onPartialResults(b: Bundle?) {
                        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { js("result", it, false) }
                    }
                    override fun onResults(b: Bundle?) {
                        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { js("result", it, true) }
                        if (keepListening) listenOnce() else { listening = false; js("end") }
                    }
                    override fun onError(e: Int) {
                        val silent = e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        if (keepListening && silent) { listenOnce(); return }
                        listening = false
                        if (!silent) js("error", if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) "not-allowed" else "network")
                        js("end")
                    }
                })
            }
        }
        listening = true
        listenOnce()
    }

    private fun listenOnce() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "he-IL")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        speech?.startListening(i)
    }

    inner class Bridge {
        @JavascriptInterface fun listen(continuous: Boolean) = runOnUiThread {
            if (!bridgeAllowed()) return@runOnUiThread
            keepListening = continuous; startListening()
        }
        @JavascriptInterface fun stopListen() = runOnUiThread {
            keepListening = false; speech?.stopListening()
            if (listening) { listening = false; js("end") }
        }
        @JavascriptInterface fun open(url: String) = runOnUiThread {
            if (bridgeAllowed()) Opener.open(this@MainActivity, url)
        }
        @JavascriptInterface fun settings() = runOnUiThread {
            if (bridgeAllowed()) openSettings()
        }
        @JavascriptInterface fun isApp(): Boolean = bridgeAllowed()
    }

    override fun onDestroy() {
        speech?.destroy()
        super.onDestroy()
    }

    companion object {
        /** Makes the page's existing webkitSpeechRecognition code use Android's recognizer. */
        const val SPEECH_POLYFILL = """
(function(){
  if (!window.CRMNative || window.__crmPoly) return; window.__crmPoly = true;
  function R(){ this.lang='he-IL'; this.interimResults=false; this.continuous=false; this._finals=[]; }
  R.prototype.start=function(){ window.__crmRec=this; this._finals=[]; CRMNative.listen(!!this.continuous); if(this.onstart) this.onstart(); };
  R.prototype.stop=function(){ CRMNative.stopListen(); };
  R.prototype.abort=function(){ CRMNative.stopListen(); };
  R.prototype.addEventListener=function(t,f){ this['on'+t]=f; };
  window.SpeechRecognition = window.webkitSpeechRecognition = R;
  function item(t, fin){ var a=[{transcript:t, confidence:1}]; a.isFinal=fin; return a; }
  window.__crmSpeech=function(type, text, fin){
    var r=window.__crmRec; if(!r) return;
    if(type==='result'){
      if(!fin && !r.interimResults) return;
      var list=r._finals.map(function(t){ return item(t,true); });
      if(fin){ r._finals.push(text); list.push(item(text,true)); } else list.push(item(text,false));
      if(r.onresult) r.onresult({resultIndex: list.length-1, results: list});
    } else if(type==='error'){ if(r.onerror) r.onerror({error:text}); }
    else if(type==='end'){ if(r.onend) r.onend(); }
  };
  document.documentElement.classList.add('in-app');
})();
"""
    }
}

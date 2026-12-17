package com.oferhed.crm

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
    private var speech: SpeechRecognizer? = null
    private var listening = false
    private var keepListening = false
    private var pendingWebPermission: PermissionRequest? = null
    private var fileCallback: ValueCallback<Array<android.net.Uri>>? = null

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
        }
        web.addJavascriptInterface(Bridge(), "CRMNative")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val url = req.url.toString()
                if (Opener.isExternal(url)) { Opener.open(this@MainActivity, url); return true }
                return false
            }
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(SPEECH_POLYFILL, null)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // window.open(...) / target=_blank: open WhatsApp etc. directly, other pages in the browser
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val tmp = WebView(this@MainActivity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                        Opener.open(this@MainActivity, req.url.toString()); v.destroy(); return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                resultMsg.sendToTarget()
                return true
            }
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(request.resources)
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
        web.loadUrl(Config.app(this))
        PushService.start(this)
    }

    override fun onResume() {
        super.onResume()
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
            pendingWebPermission?.let { if (ok) it.grant(it.resources) else it.deny() }
            pendingWebPermission = null
        } else if (code == 12 && ok) {
            startListening()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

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
        @JavascriptInterface fun listen(continuous: Boolean) = runOnUiThread { keepListening = continuous; startListening() }
        @JavascriptInterface fun stopListen() = runOnUiThread { keepListening = false; speech?.stopListening(); if (listening) { listening = false; js("end") } }
        @JavascriptInterface fun open(url: String) = runOnUiThread { Opener.open(this@MainActivity, url) }
        @JavascriptInterface fun settings() = runOnUiThread { openSettings() }
        @JavascriptInterface fun isApp(): Boolean = true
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

package com.example.viewwebpage // Match your package name

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val loginUrl = "https://aiimsbathinda.prd.dcservices.in/AHIMSG5/hissso/Login"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Simple layout: WebView + floating "Capture Structure" button
        val root = FrameLayout(this)
        webView = WebView(this)
        root.addView(webView)

        val captureBtn = Button(this).apply {
            text = "Capture Page Structure"
            setOnClickListener { captureRedactedStructure() }
        }
        val btnParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END
        ).apply { setMargins(0, 0, 32, 48) }
        root.addView(captureBtn, btnParams)

        setContentView(root)

        setupWebView()

        if (getSavedCreds().first.isEmpty()) {
            showCredentialsDialog()
        } else {
            webView.loadUrl(loginUrl)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        webView.addJavascriptInterface(WebAppBridge(), "AndroidBridge")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url.contains("/hissso/Login", ignoreCase = true)) {
                    injectAutoFillAndReadCaptcha()
                }
            }
        }
    }

    private fun injectAutoFillAndReadCaptcha() {
        val (user, pass) = getSavedCreds()
        val safeUser = user.replace("'", "\\'")
        val safePass = pass.replace("'", "\\'")

        // Fill credentials and extract CAPTCHA via canvas (avoids reloading the image)
        val js = """
            (function() {
                var u = document.getElementsByName('varUserName')[0];
                var p = document.getElementsByName('varPassword')[0];
                var img = document.getElementById('captchaImg');
                var err = document.getElementById('divElementErrorsId');
                
                if (u && p) {
                    u.value = '$safeUser';
                    p.value = '$safePass';
                }
                
                var errText = err ? err.innerText.trim() : "";
                
                function sendCaptcha() {
                    if (!img || !img.complete || img.naturalWidth === 0) {
                        setTimeout(sendCaptcha, 300);
                        return;
                    }
                    var canvas = document.createElement('canvas');
                    canvas.width = img.naturalWidth;
                    canvas.height = img.naturalHeight;
                    canvas.getContext('2d').drawImage(img, 0, 0);
                    var dataUrl = canvas.toDataURL('image/png');
                    AndroidBridge.onCaptchaReady(dataUrl, errText);
                }
                sendCaptcha();
            })();
        """.trimIndent()

        webView.evaluateJavascript(js, null)
    }

    private fun submitCaptcha(code: String) {
        val safeCode = code.replace("'", "\\'")
        val js = """
            (function() {
                var box = document.getElementById('captchaTxtBox');
                var btn = document.getElementById('loginid');
                if (box && btn) {
                    box.value = '$safeCode';
                    btn.click();
                }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun captureRedactedStructure() {
        // Extracts URLs, iframes, dropdowns, and table headers WITHOUT patient data
        val js = """
            (function() {
                function inspectDoc(doc, label) {
                    var info = { label: label, url: doc.location.href, selects: [], tables: [] };
                    doc.querySelectorAll('select').forEach(function(s) {
                        info.selects.push({
                            id: s.id, name: s.name,
                            optionsCount: s.options.length,
                            sampleOption: s.options[0] ? s.options[0].text : ""
                        });
                    });
                    doc.querySelectorAll('table').forEach(function(t, idx) {
                        var headers = [];
                        t.querySelectorAll('th').forEach(function(th) { headers.push(th.innerText.trim()); });
                        if (headers.length > 0) {
                            info.tables.push({ id: t.id, className: t.className, headers: headers });
                        }
                    });
                    return info;
                }
                var result = [inspectDoc(document, 'main')];
                document.querySelectorAll('iframe, frame').forEach(function(f, i) {
                    try {
                        result.push(inspectDoc(f.contentDocument || f.contentWindow.document, 'frame_' + i + '_' + (f.id || f.name)));
                    } catch(e) {
                        result.push({ label: 'frame_' + i, error: 'cross-origin', src: f.src });
                    }
                });
                AndroidBridge.onStructureCaptured(JSON.stringify(result, null, 2));
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    inner class WebAppBridge {
        @JavascriptInterface
        fun onCaptchaReady(base64DataUrl: String, errorMsg: String) {
            runOnUiThread { showCaptchaDialog(base64DataUrl, errorMsg) }
        }

        @JavascriptInterface
        fun onStructureCaptured(json: String) {
            runOnUiThread {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("HMIS Structure", json))
                Toast.makeText(this@MainActivity, "Redacted structure copied to clipboard!", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showCaptchaDialog(base64DataUrl: String, errorMsg: String) {
        val pureBase64 = base64DataUrl.substringAfter(",")
        val bytes = Base64.decode(pureBase64, Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        if (errorMsg.isNotEmpty()) {
            layout.addView(TextView(this).apply {
                text = errorMsg
                setTextColor(0xFFD32F2F.toInt())
            })
        }
        layout.addView(ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(500, 180)
        })
        val input = EditText(this).apply { hint = "Enter 6-char CAPTCHA" }
        layout.addView(input)

        AlertDialog.Builder(this)
            .setTitle("AIIMS Bathinda Login")
            .setView(layout)
            .setCancelable(false)
            .setPositiveButton("Login") { _, _ -> submitCaptcha(input.text.toString().trim()) }
            .setNeutralButton("Change Creds") { _, _ -> showCredentialsDialog() }
            .show()
    }

    private fun showCredentialsDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val userInput = EditText(this).apply { hint = "HMIS User ID" }
        val passInput = EditText(this).apply {
            hint = "Password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(userInput)
        layout.addView(passInput)

        AlertDialog.Builder(this)
            .setTitle("Save HMIS Credentials (On-Device)")
            .setView(layout)
            .setCancelable(false)
            .setPositiveButton("Save & Login") { _, _ ->
                saveCreds(userInput.text.toString().trim(), passInput.text.toString())
                webView.loadUrl(loginUrl)
            }
            .show()
    }

    private fun getPrefs() = EncryptedSharedPreferences.create(
        this,
        "hmis_secure_prefs",
        MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    private fun saveCreds(u: String, p: String) {
        getPrefs().edit().putString("u", u).putString("p", p).apply()
    }

    private fun getSavedCreds(): Pair<String, String> {
        val prefs = getPrefs()
        return Pair(prefs.getString("u", "") ?: "", prefs.getString("p", "") ?: "")
    }
}

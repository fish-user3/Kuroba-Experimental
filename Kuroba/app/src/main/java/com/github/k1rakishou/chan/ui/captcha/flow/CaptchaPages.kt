package com.github.k1rakishou.chan.ui.captcha.flow

/**
 * Pages with nothing but the captcha.
 * */
internal object CaptchaPages {
  const val JS_INTERFACE_NAME = "KurobaCaptcha"

  /**
   * The policy only allows the captcha provider's scripts, neither the site nor its users can put anything in here.
   * */
  fun widget(widget: CaptchaWidget, isDarkTheme: Boolean, nonce: String): String {
    val provider = widget.provider
    val hosts = provider.hosts
    val policy = "default-src 'none'; script-src 'nonce-$nonce' $hosts; style-src 'unsafe-inline' $hosts; " +
      "img-src data: $hosts; connect-src $hosts; frame-src $hosts; base-uri 'none'; form-action 'none'"
    val theme = if (isDarkTheme) "dark" else "light"

    return """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="$policy">
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>body { margin: 8px 0; background: transparent; } #captcha { display: flex; justify-content: center; }</style>
</head>
<body>
<div id="captcha"></div>
<script nonce="$nonce">
function onCaptchaLoaded() {
  ${provider.jsObject}.render('captcha', {
    sitekey: '${widget.siteKey}',
    theme: '$theme',
    callback: function(token) { $JS_INTERFACE_NAME.onToken(token); },
    'error-callback': function(code) { $JS_INTERFACE_NAME.onError(String(code)); }
  });
}
</script>
<script nonce="$nonce" src="${provider.scriptUrl}?render=explicit&onload=onCaptchaLoaded" async defer></script>
</body>
</html>
    """.trim()
  }

  /**
   * [captchaHtml] comes from the site, so scripts and any kind of loading are forbidden (javascript and network are
   * also disabled in the WebView itself).
   * */
  fun text(captchaHtml: String): String {
    val policy = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'"

    return """
<!DOCTYPE html>
<html>
<head>
<meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="$policy">
<meta name="viewport" content="width=device-width, initial-scale=1">
</head>
<body style="background: #fff; color: #000; display: flex; justify-content: center">
<div>$captchaHtml</div>
</body>
</html>
    """.trim()
  }
}

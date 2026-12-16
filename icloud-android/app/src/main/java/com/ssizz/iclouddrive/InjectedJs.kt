package com.ssizz.iclouddrive

/**
 * iCloud 페이지 안에 넣는 스크립트.
 *
 * iCloud 웹은 파일을 내려줄 때 브라우저 메모리 속 파일(blob:)을 만들고
 * <a download="이름.ext" href="blob:..."> 를 click() 한다. WebView 는 이것을 저장하지 못하므로
 * click() 을 가로채 파일을 조각내어 네이티브(ICloudBridge)로 보낸다.
 * 네이티브가 조각마다 응답(ok)을 보내야 다음 조각을 보내므로 메모리가 쌓이지 않는다.
 *
 * ICloudBridge 는 WebViewCompat.addWebMessageListener 로 iCloud 도메인 페이지에만 주입된다.
 */
object InjectedJs {
    const val BRIDGE = "ICloudBridge"

    const val DOWNLOAD_HOOK = """(function() {
  if (window.__icloudDl) return;
  window.__icloudDl = true;
  var CHUNK = 786432;
  var waiters = {};
  var seq = 0;
  var wired = false;
  function bridge() {
    var b = window.$BRIDGE;
    if (b && !wired) {
      wired = true;
      b.onmessage = function(ev) {
        try {
          var m = JSON.parse(ev.data);
          var w = waiters[m.id];
          if (w) { delete waiters[m.id]; w(m); }
        } catch (e) {}
      };
    }
    return b;
  }
  function call(msg) {
    return new Promise(function(res) {
      waiters[msg.id] = res;
      bridge().postMessage(JSON.stringify(msg));
    });
  }
  function b64(blob) {
    return new Promise(function(res, rej) {
      var r = new FileReader();
      r.onload = function() { var s = r.result; res(s.substring(s.indexOf(',') + 1)); };
      r.onerror = function() { rej(r.error); };
      r.readAsDataURL(blob);
    });
  }
  async function save(blob, name, mime) {
    var id = 'd' + Date.now() + '_' + (seq++);
    var m = await call({t: 'begin', id: id, name: name || '', mime: mime || blob.type || '', size: blob.size});
    if (!m.ok) return;
    for (var off = 0; off < blob.size; off += CHUNK) {
      var data = await b64(blob.slice(off, off + CHUNK));
      m = await call({t: 'chunk', id: id, data: data});
      if (!m.ok) return;
    }
    await call({t: 'end', id: id});
  }
  function fromUrl(url, name, mime) {
    if (!bridge()) return false;
    fetch(url)
      .then(function(r) { return r.blob(); })
      .then(function(b) { return save(b, name, mime); })
      .catch(function(e) { bridge().postMessage(JSON.stringify({t: 'fail', id: '', msg: String(e)})); });
    return true;
  }
  window.__icloudSaveUrl = fromUrl;
  var orig = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function() {
    try {
      var h = this.href || '';
      var isBlob = h.indexOf('blob:') === 0;
      var isData = h.indexOf('data:') === 0 && this.hasAttribute('download');
      if ((isBlob || isData) && fromUrl(h, this.download || '', '')) return;
    } catch (e) {}
    return orig.apply(this, arguments);
  };
})();"""
}

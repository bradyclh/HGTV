// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star.core

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A one-use, short-lived LAN form. The page itself carries no cookies, no external resources and
 * nothing stored server-side; it only receives what the operator types on the phone and hands the
 * value to [onQuery].
 *
 * 同一份实现服务两个表单：[Form.search]（手机输入剧名）与 [Form.sessionToken]（粘贴搜索登录态）。
 */
class PhoneSearchServer(
    address: String,
    private val onQuery: (String)->Unit,
    private val onExpired: ()->Unit = {},
    ttlMillis: Long = 300_000,
    private val form: Form = Form.search
): Closeable {
    /** 表单文案与校验：[field] 是表单字段名，[maxLength] 是字符上限，[maxBytes] 是请求体上限。 */
    class Form(val title: String,val prompt: String,val field: String,val placeholder: String,val submit: String,val done: String,val maxLength: Int,val maxBytes: Int) {
        companion object {
            val search=Form("在電視上搜尋","輸入劇名，電視會按目前選擇的漫劇或短劇分類搜尋。","query","輸入劇名或關鍵詞","發送到電視","已發送到電視",80,4096)
            /** 观看记录同步的配对连结（Cloudflare Worker 网址 + #t=TOKEN），手机上贴比遥控器打字快。 */
            val syncLink=Form("連結觀看紀錄同步","貼上同步服務的配對連結（形如 https://hgtv-sync.xxx.workers.dev/#t=…），電視只用它同步觀看紀錄。","link","貼上配對連結","儲存到電視","已儲存到電視",1024,4096)
            val sessionToken=Form("填寫搜尋登入狀態","貼上 App 抓到的 x-tt-token（整段 Cookie 也可以）。電視只把它用在搜尋請求上，不連網核對、不上傳。","token","貼上 x-tt-token","儲存到電視","已儲存到電視",4096,8192)
        }
    }
    private val stopped=AtomicBoolean(false)
    private val consumed=AtomicBoolean(false)
    private val local=InetAddress.getByName(address).also { require(it.isLoopbackAddress || it.isSiteLocalAddress) }
    private val localAddress=local.hostAddress
    // 只绑在这块网卡上，跟另外两个本机页面一致；不对 0.0.0.0（含公网 / VPN 接口）开放。
    private val listener=ServerSocket(0,4,local).apply { soTimeout=500 }
    private val deadline=System.nanoTime()+ttlMillis.coerceIn(1,300_000)*1_000_000
    private val token=ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    private val host="$localAddress:${listener.localPort}"
    val url="http://$host/$token"
    private val thread=Thread({ serve() },"hgtv-phone-input").apply { isDaemon=true }
    init {
        thread.start()
    }
    override fun close() { stopped.set(true); runCatching { listener.close() } }
    private fun serve() {
        try {
            while(!stopped.get() && System.nanoTime()<deadline) {
                val client=try { listener.accept() } catch(_: SocketTimeoutException) { continue }
                client.use { socket ->
                    socket.soTimeout=2000
                    try { handle(socket) } catch(_: Exception) { /* Discard malformed or disconnected requests. */ }
                }
            }
        } catch(_: Exception) { /* Closing the dialog interrupts accept(). */ }
        finally {
            val expired=!stopped.get() && !consumed.get()
            close()
            if(expired) onExpired()
        }
    }
    private fun line(input: InputStream, max: Int): String {
        val out=ByteArrayOutputStream()
        while(out.size()<max) {
            val next=input.read()
            if(next<0) throw java.io.EOFException()
            if(next==10) return out.toString("US-ASCII").trimEnd('\r')
            out.write(next)
        }
        throw java.io.IOException("Header too large")
    }
    private fun handle(socket: Socket) {
        if(!socket.inetAddress.let { it.isLoopbackAddress || it.isSiteLocalAddress }) return
        val input=socket.getInputStream().buffered()
        val request=line(input,1024).split(' ')
        if(request.size!=3) return
        val headers=mutableMapOf<String,String>()
        var bytes=0
        while(true) {
            val next=line(input,4096); bytes+=next.length+2
            if(bytes>8192) return respond(socket,431,"請求過大")
            if(next.isEmpty()) break
            val at=next.indexOf(':'); if(at<=0) return respond(socket,400,"請求格式錯誤")
            val key=next.substring(0,at).lowercase(Locale.ROOT)
            if(headers.put(key,next.substring(at+1).trim())!=null) return respond(socket,400,"重複請求標頭")
        }
        if(stopped.get() || consumed.get() || System.nanoTime()>=deadline) return respond(socket,410,"QR 碼已失效，請在電視上重新開啟手機輸入")
        if(headers["host"]!=host || request[1] !in listOf("/$token","/$token/submit")) return respond(socket,404,"頁面不存在")
        if(request[0]=="GET" && request[1]=="/$token") {
            return respond(socket,200,"""<h1>${form.title}</h1><p>${form.prompt}</p><form method="post" action="/$token/submit"><input name="${form.field}" maxlength="${form.maxLength}" required autofocus placeholder="${form.placeholder}" autocomplete="off"><button>${form.submit}</button></form><p>頁面僅在電視的輸入視窗開啟期間有效，最長 5 分鐘。</p>""")
        }
        if(request[0]!="POST" || request[1]!="/$token/submit") return respond(socket,405,"不支援的操作")
        if(headers["origin"]!=null && headers["origin"]!="http://$host") return respond(socket,403,"來源不匹配")
        if(headers.containsKey("transfer-encoding") || headers["content-type"]?.substringBefore(';')!="application/x-www-form-urlencoded") return respond(socket,400,"請求格式錯誤")
        val length=headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..form.maxBytes } ?: return respond(socket,413,"輸入內容過長")
        val body=ByteArray(length); var offset=0
        while(offset<body.size) { val n=input.read(body,offset,body.size-offset); if(n<0) return; offset+=n }
        val fields=String(body,Charsets.UTF_8).split('&').map { it.split('=',limit=2) }
        if(fields.size!=1 || fields[0].size!=2 || fields[0][0]!=form.field) return respond(socket,400,"請填寫內容後再提交")
        val query=runCatching { URLDecoder.decode(fields[0][1],"UTF-8").trim() }.getOrNull()
        if(query.isNullOrBlank() || query.length>form.maxLength || query.any { it.isISOControl() }) return respond(socket,400,"請輸入 1—${form.maxLength} 個字元")
        if(stopped.get() || System.nanoTime()>=deadline || !consumed.compareAndSet(false,true)) return respond(socket,410,"QR 碼已失效")
        try { respond(socket,200,"<h1>${form.done}</h1><p>請回到電視繼續。</p>") }
        finally { close(); onQuery(query) }
    }
    private fun respond(socket: Socket, code: Int, message: String) {
        val body="""<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>紅果TV · ${form.title}</title><style>body{font:18px sans-serif;background:#10131b;color:#f4f5f8;max-width:500px;margin:40px auto;padding:20px}input,button{box-sizing:border-box;width:100%;font:inherit;padding:16px;margin:10px 0;border-radius:8px}button{background:#ff634c;color:white;border:0}p{line-height:1.6}</style></head><body>$message</body></html>""".toByteArray(Charsets.UTF_8)
        val header="HTTP/1.1 $code Response\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray(Charsets.US_ASCII)); write(body); flush() }
    }
}

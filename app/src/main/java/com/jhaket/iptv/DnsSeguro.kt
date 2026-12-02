package com.jhaket.iptv

import android.content.Context
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * DNS seguro (DNS sobre HTTPS) para el reproductor.
 *
 * Algunos proveedores de internet bloquean servidores de listas tocando el DNS (la
 * "guía telefónica" que traduce el nombre del servidor a su dirección). Con esta opción
 * el reproductor ExoPlayer le pregunta a Cloudflare o a Quad9 por una conexión cifrada,
 * que el proveedor no puede alterar. Si el DNS seguro no responde, se usa el normal.
 * VLC tiene su propia conexión y no pasa por acá.
 */
object DnsSeguro {
    private const val PREFS = "jhaket"

    fun elegido(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("dns", "") ?: ""

    fun elegir(ctx: Context, v: String) {
        val limpio = if (v == "cloudflare" || v == "quad9") v else ""
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("dns", limpio).apply()
        cache = null
    }

    @Volatile private var cache: Pair<String, OkHttpClient>? = null

    /** Cliente con DNS seguro, o null si está en "normal". */
    fun cliente(ctx: Context): OkHttpClient? {
        val v = elegido(ctx)
        if (v.isEmpty()) return null
        cache?.let { if (it.first == v) return it.second }
        val (url, ips) = if (v == "quad9")
            "https://dns.quad9.net/dns-query" to listOf("9.9.9.9", "149.112.112.112")
        else
            "https://cloudflare-dns.com/dns-query" to listOf("1.1.1.1", "1.0.0.1")
        val base = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val doh = DnsOverHttps.Builder()
            .client(base)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(ips.map { InetAddress.getByName(it) })
            .includeIPv6(false)
            .build()
        val conRespaldo = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = try {
                doh.lookup(hostname)
            } catch (e: Exception) {
                Dns.SYSTEM.lookup(hostname)
            }
        }
        val c = base.newBuilder().dns(conRespaldo).followRedirects(true).followSslRedirects(true).build()
        cache = v to c
        return c
    }
}

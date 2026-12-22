/*
 * Copyright (c) 2005, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.script.rhino

import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.lang.reflect.Member
import java.nio.file.FileSystem
import java.nio.file.Path

/**
 * 限制脚本能访问的 Java 类：白名单 [allowedClassNamesMatcher] 里的包，再去掉 [protectedClassNamesMatcher] 里的敏感类。
 *
 * 以前只有黑名单，JDK 和依赖里总有漏网的类（commons-text 的 StringLookup 能读任意文件和环境变量、
 * java.util.logging.FileHandler 能写文件等），每次升级依赖还可能带来新的，所以改成白名单：
 * 只放行书源用得到的字符串、集合、加解密、网页解析和请求等。Android 上没有的类（java.awt、javax.swing 等）书源不会用到。
 *
 * 有书源确实需要名单外的类时，确认它不能读写文件、起线程、反射或绕过 NetworkGuard 发请求后再加。
 */
object RhinoClassShutter : ClassShutter {

    private val allowedClassNamesMatcher by lazy {
        listOf(
            "java.lang",
            "java.util",
            "java.math",
            "java.text",
            "java.time",
            "java.security",
            "java.net",
            "java.io",
            "java.nio",
            "javax.crypto",
            "kotlin",
            // android.util.Base64、TextUtils 等的替代实现
            "android",
            "org.jsoup",
            "org.w3c.dom",
            "org.seimicrawler.xpath",
            "okhttp3",
            "okio",
            "com.google.gson",
            "com.jayway.jsonpath",
            "net.minidev.json",
            "org.brotli.dec",
            "org.apache.commons.text.StringEscapeUtils",
            "cn.hutool.crypto",
            // hutool-core 里能读文件、发请求、反射的工具类很多，只放行这些
            "cn.hutool.core.codec",
            "cn.hutool.core.collection",
            "cn.hutool.core.date",
            "cn.hutool.core.map",
            "cn.hutool.core.math",
            "cn.hutool.core.text",
            "cn.hutool.core.lang.UUID",
            "cn.hutool.core.util.ArrayUtil",
            "cn.hutool.core.util.ByteUtil",
            "cn.hutool.core.util.CharUtil",
            "cn.hutool.core.util.CharsetUtil",
            "cn.hutool.core.util.EscapeUtil",
            "cn.hutool.core.util.HashUtil",
            "cn.hutool.core.util.HexUtil",
            "cn.hutool.core.util.IdUtil",
            "cn.hutool.core.util.NumberUtil",
            "cn.hutool.core.util.RandomUtil",
            "cn.hutool.core.util.ReUtil",
            "cn.hutool.core.util.StrUtil",
            "io.legado.app",
        ).let { ClassNameMatcher(it) }
    }

    /** 白名单的包里不能访问的类和子包 */
    private val protectedClassNamesMatcher by lazy {
        listOf(
            "java.lang.Class",
            "java.lang.ClassLoader",
            "java.lang.Module",
            "java.lang.ModuleLayer",
            "java.lang.Process",
            "java.lang.ProcessBuilder",
            "java.lang.ProcessHandle",
            "java.lang.ProcessImpl",
            "java.lang.Runtime",
            "java.lang.StackWalker",
            "java.lang.ThreadGroup",
            "java.lang.classfile",
            "java.lang.foreign",
            "java.lang.instrument",
            "java.lang.invoke",
            "java.lang.management",
            "java.lang.module",
            "java.lang.reflect",
            // java.lang.Thread 不按名字屏蔽：书源常用 java.lang.Thread.sleep 等待，
            // 由 RhinoWrapFactory 换成只有 sleep 的 ScriptThread；Thread 实例仍由下面的 protectedClasses 挡住

            "java.io.Console",
            "java.io.File",
            "java.io.FileDescriptor",
            "java.io.FileInputStream",
            "java.io.FileOutputStream",
            "java.io.FileReader",
            "java.io.FileWriter",
            "java.io.ObjectInputStream",
            "java.io.ObjectOutputStream",
            "java.io.PrintStream",
            "java.io.PrintWriter",
            "java.io.RandomAccessFile",
            "java.io.UnixFileSystem",
            "java.io.WinNTFileSystem",
            "java.nio.channels",
            "java.nio.file",
            "java.util.Formatter",
            "java.util.logging",
            "java.util.jar",
            "java.util.prefs",
            "java.util.zip.ZipFile",

            "java.util.ResourceBundle",
            "java.util.ServiceLoader",
            "java.util.spi",

            // 起线程可绕过书源超时和取消
            "java.util.Timer",
            "java.util.concurrent.CompletableFuture",
            "java.util.concurrent.Executors",
            "java.util.concurrent.ForkJoinPool",
            "java.util.concurrent.ForkJoinTask",
            "java.util.concurrent.ScheduledThreadPoolExecutor",
            "java.util.concurrent.StructuredTaskScope",
            "java.util.concurrent.SubmissionPublisher",
            "java.util.concurrent.ThreadPoolExecutor",

            // 直接发网络请求会绕过内网防护（NetworkGuard 只作用于引擎的 OkHttp）。
            // java.net.URL 不整类屏蔽——书源常用它解析地址，改为屏蔽发请求的方法（见 RhinoWrapFactory）
            "java.net.Authenticator",
            "java.net.CookieHandler",
            "java.net.DatagramSocket",
            "java.net.HttpURLConnection",
            "java.net.Inet4Address",
            "java.net.Inet6Address",
            "java.net.InetAddress",
            "java.net.JarURLConnection",
            "java.net.MulticastSocket",
            "java.net.NetworkInterface",
            "java.net.Proxy",
            "java.net.ProxySelector",
            "java.net.ResponseCache",
            "java.net.ServerSocket",
            "java.net.Socket",
            "java.net.URLClassLoader",
            "java.net.URLStreamHandler",
            "java.net.http",
            "java.net.spi",

            "java.security.AccessController",
            "java.security.Policy",
            "java.security.Security",
            "java.security.cert.CertPathBuilder",
            "java.security.cert.CertPathValidator",
            "java.security.cert.CertStore",

            "kotlin.concurrent",
            "kotlin.io",
            "kotlin.reflect",
            "kotlin.system",

            "okio.FileSystem",
            "okio.JvmFileHandle",
            "okio.JvmSystemFileSystem",
            "okio.NioFileSystemFileHandle",
            "okio.NioSystemFileSystem",
            "okio.Path",

            "cn.hutool.core.text.csv",

            // Engine.store 能读写所有用户的 Cookie、缓存，Engine.secret 是登录信息的加密密钥
            "io.legado.app.help.engine",
            // 按路径读写、清空文件
            "io.legado.app.lib.mobi",
            "io.legado.app.model.localBook",
            "io.legado.app.utils.ACache",
            "io.legado.app.utils.EncodingDetect",
        ).let { ClassNameMatcher(it) }
    }

    /** System 只放行这些，其余的能读环境变量、系统属性，或让服务退出 */
    private val systemAllowedNames =
        setOf("currentTimeMillis", "nanoTime", "lineSeparator", "arraycopy", "identityHashCode")

    private val protectedClasses by lazy {
        arrayOf(
            ClassLoader::class.java,
            Class::class.java,
            Member::class.java,
            Context::class.java,
            ObjectInputStream::class.java,
            ObjectOutputStream::class.java,
            okio.FileSystem::class.java,
            okio.FileHandle::class.java,
            okio.Path::class.java,
            FileSystem::class.java,
            Path::class.java,
            // 即使通过别的途径拿到实例（如 new java.lang.Thread(..)）也挡住
            java.net.Socket::class.java,
            java.net.ServerSocket::class.java,
            java.net.URLConnection::class.java,
            Thread::class.java,
        )
    }

    fun visibleToScripts(obj: Any): Boolean {
        when (obj) {
            is ClassLoader,
            is Class<*>,
            is Member,
            is Context,
            is ObjectInputStream,
            is ObjectOutputStream,
            is okio.FileSystem,
            is okio.FileHandle,
            is okio.Path,
            is FileSystem,
            is Path,
            is java.net.Socket,
            is java.net.ServerSocket,
            is java.net.URLConnection,
            is Thread -> return false
        }
        return visibleToScripts(obj.javaClass.name)
    }

    fun visibleToScripts(clazz: Class<*>): Boolean {
        protectedClasses.forEach {
            if (it.isAssignableFrom(clazz)) {
                return false
            }
        }
        return visibleToScripts(clazz.name)
    }

    fun wrapJavaClass(scope: Scriptable, javaClass: Class<*>): Scriptable {
        return when (javaClass) {
            System::class.java -> ProtectedNativeJavaClass(scope, javaClass) { it !in systemAllowedNames }
            // 影响整个服务的全局设置
            java.net.URL::class.java -> ProtectedNativeJavaClass(scope, javaClass) { it == "setURLStreamHandlerFactory" }
            java.util.Locale::class.java, java.util.TimeZone::class.java ->
                ProtectedNativeJavaClass(scope, javaClass) { it == "setDefault" || it == "default" }

            else -> ProtectedNativeJavaClass(scope, javaClass)
        }
    }

    override fun visibleToScripts(fullClassName: String): Boolean {
        // 数组（元素取出时单独检查）、JavaAdapter 生成的类（adapter1）没有包名
        if (fullClassName.startsWith("[") || '.' !in fullClassName) return true
        return allowedClassNamesMatcher.match(fullClassName) && !protectedClassNamesMatcher.match(fullClassName)
    }

}

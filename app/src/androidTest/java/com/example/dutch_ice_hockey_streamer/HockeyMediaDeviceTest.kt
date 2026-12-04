package com.example.dutch_ice_hockey_streamer

import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.dutch_ice_hockey_streamer.hockey.*
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class HockeyMediaDeviceTest {
    @Test fun thumbnailReadinessRequiresCurrentGameAndDecodedTeamLogos() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        lateinit var webView: WebView
        val image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.RED)
        val bytes = ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        image.recycle()
        val dataUrl = JSONObject.quote("data:image/png;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP))
        fun evaluate(script: String): String {
            val done = CountDownLatch(1)
            val answer = AtomicReference<String>()
            instrumentation.runOnMainSync {
                webView.evaluateJavascript(script) { answer.set(it); done.countDown() }
            }
            assertTrue("Overlay script did not finish", done.await(5, TimeUnit.SECONDS))
            return answer.get()
        }
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue(loaded.await(10, TimeUnit.SECONDS))
            assertEquals("false", evaluate("""
                window.setHockeyMediaChunk('missing',{HOME:$dataUrl});
                window.finishHockeyMedia('missing',1);
                window.updateHockey({gameId:'game',graphic:'START',broadcasterLogoDataUrl:''});
                window.hockeyThumbnailReady('game');
            """.trimIndent()))
            assertEquals("false", evaluate("""
                window.setHockeyMediaChunk('complete',{HOME:$dataUrl,AWAY:$dataUrl});
                window.finishHockeyMedia('complete',2);
                window.hockeyThumbnailReady('game');
            """.trimIndent()))
            evaluate("window.updateHockey({gameId:'game',graphic:'START',broadcasterLogoDataUrl:''})")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var ready = false
            while (!ready && System.nanoTime() < deadline) {
                ready = evaluate("window.hockeyThumbnailReady('game')") == "true"
                if (!ready) Thread.sleep(50)
            }
            assertTrue("Both decoded team logos must enable capture", ready)
            assertEquals("false", evaluate("window.hockeyThumbnailReady('other-game')"))
            assertEquals("false", evaluate("""
                document.querySelector('.start-crest img').src='data:image/png;base64,broken';
                window.hockeyThumbnailReady('game');
            """.trimIndent()))
            assertEquals("false", evaluate("""
                window.updateHockey({gameId:'game',graphic:'SCOREBOARD'});
                window.hockeyThumbnailReady('game');
            """.trimIndent()))
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun deletingGameMediaCachePreservesOtherEntries() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-cache-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val cache = HockeyDiscoveryDiskCache(context)
        val mediaKey = "a".repeat(64)
        val otherKey = "b".repeat(64)
        try {
            cache.write(mediaKey, "image")
            cache.write(otherKey, "other")
            cache.delete(mediaKey)
            assertNull(cache.read(mediaKey))
            assertEquals("other", cache.read(otherKey))
        } finally {
            cache.delete(mediaKey)
            cache.delete(otherKey)
            assertTrue(File(directory, "hockey_discovery").delete())
            assertTrue(directory.delete())
        }
    }

    @Test fun scoreboardTextPersistsAndOlderBrandingLoadsWithoutIt() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-branding-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val store = HockeyBrandingStore(context)
        val file = File(directory, "hockey_branding.json")
        try {
            file.writeText("""{"version":1,"broadcasterName":"Studio"}""")
            assertEquals("", store.load()!!.scoreboardText)
            val branding = HockeyBranding(broadcasterName = "Studio", scoreboardText = "example.test")
            store.save(branding)
            assertEquals(branding, store.load())
        } finally {
            assertTrue(file.delete())
            assertTrue(directory.delete())
        }
    }

    @Test fun downloadsBoundedPngAndRestoresPreparedSession() = runBlocking {
        val source = Bitmap.createBitmap(512, 256, Bitmap.Config.ARGB_8888)
        source.eraseColor(android.graphics.Color.RED)
        val bytes = ByteArrayOutputStream().use {
            assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it))
            it.toByteArray()
        }
        source.recycle()
        var requests = 0
        val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(bytes.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val downloader = HockeyHttpMediaDownloader(http)
        val image = downloader.download("https://api.hockeydata.net//img/icehockey/test.png")
        val decoded = Base64.decode(image.substringAfter(','), Base64.NO_WRAP)
        val bitmap = BitmapFactory.decodeByteArray(decoded, 0, decoded.size)
        assertEquals(128, bitmap.width)
        assertEquals(64, bitmap.height)
        bitmap.recycle()
        assertEquals(1, requests)
        try {
            downloader.download("https://example.test/img/test.png")
            fail("Unexpected external image request")
        } catch (_: IOException) {
            assertEquals(1, requests)
        }
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "hockey-media-test-${System.nanoTime()}")
        assertTrue(directory.mkdirs())
        val context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = directory
        }
        val store = HockeySessionStore(context)
        try {
            val game = HockeyScheduleGame("g", "d", "h", "a", "Home", "Away",
                null, null, null, null, false, false)
            val prepared = HockeyPreparedGame(game, JSONObject(), JSONObject(), JSONObject(),
                mapOf("HOME" to image, "AWAY:0" to image), "a".repeat(64))
            store.save(prepared, HockeyGraphic.LINEUPS)
            val restored = store.load()!!
            assertEquals(prepared.media, restored.prepared.media)
            assertEquals(prepared.mediaCacheKey, restored.prepared.mediaCacheKey)
            assertEquals(HockeyGraphic.LINEUPS, restored.graphic)
        } finally {
            store.save(null, null)
            assertTrue(directory.delete())
        }
    }

    @Test fun rejectsUnsupportedImageResponse() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("<svg/>".toByteArray().toResponseBody("image/svg+xml".toMediaType())).build()
        }.build()
        try {
            HockeyHttpMediaDownloader(http).download("https://api.hockeydata.net/img/test.svg")
            fail("SVG must not be loaded as a raster image")
        } catch (_: IOException) {
            Unit
        }
    }

    @Test fun rejectsUntrustedUrlsAndOversizedOrInvalidRasterData() = runBlocking {
        var requests = 0
        var content = byteArrayOf(1, 2, 3)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(content.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val downloader = HockeyHttpMediaDownloader(http)
        for (url in listOf(
            "http://api.hockeydata.net/img/a.png",
            "https://api.hockeydata.net.example.test/img/a.png",
            "https://api.hockeydata.net:444/img/a.png",
            "https://user@api.hockeydata.net/img/a.png",
            "https://api.hockeydata.net/data/a.png"
        )) {
            try {
                downloader.download(url)
                fail("Untrusted URL was accepted")
            } catch (_: IOException) {
                assertEquals(0, requests)
            }
        }
        for (body in listOf(byteArrayOf(1, 2, 3), ByteArray(2 * 1024 * 1024 + 1))) {
            content = body
            try {
                downloader.download("https://api.hockeydata.net/img/a.png")
                fail("Invalid or oversized image was accepted")
            } catch (_: IOException) {
                Unit
            }
        }
        assertEquals(2, requests)
    }

    @Test fun internalWebViewRendersTeamAndPlayerMedia() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val result = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    loaded.countDown()
                }

            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue("Overlay page did not load", loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        const img='data:image/png;base64,AA==';
                        window.setHockeyMediaChunk('v',{HOME:img,'HOME:0':img});
                        if(window.finishHockeyMedia('v',3)) return false;
                        window.setHockeyMediaChunk('v',{AWAY:img});
                        if(!window.finishHockeyMedia('v',3)) return false;
                        const player={imageKey:'HOME:0',side:'HOME',name:'Player',number:'8',position:'F'};
                        for(const graphic of ['TEAMS','LINEUPS']) {
                            window.updateHockey({graphic,homeName:'Home',awayName:'Away',items:[player]});
                            if(document.querySelectorAll('.team-title img').length!==2 ||
                                document.querySelector('.topline .heading')?.textContent!==graphic ||
                                document.querySelectorAll('.card .portrait').length!==1 ||
                                document.querySelector('.card .badge img')?.getAttribute('src')!==img ||
                                document.querySelector('.card .num')?.textContent!=='#8' ||
                                document.querySelector('.card .name')?.textContent!=='Player' ||
                                document.querySelector('.card .position')?.textContent!=='F') return false;
                        }
                        window.updateHockey({graphic:'EVENTS',homeName:'Home',awayName:'Away',
                            items:[{...player,title:'GOAL'}]});
                        if(document.querySelectorAll('.event .card .portrait').length!==1 ||
                            document.querySelector('.event .card .badge img')?.getAttribute('src')!==img ||
                            document.querySelector('.event .card .num')?.textContent!=='#8' ||
                            document.querySelector('.event .card .name')?.textContent!=='Player' ||
                            document.querySelector('.event .card .position')?.textContent!=='F') return false;
                        const eventCard=document.querySelector('.event .card');
                        window.updateHockey({graphic:'EVENTS',homeName:'Home',awayName:'Away',clock:'19:59',
                            items:[{...player,title:'GOAL'}]});
                        if(document.querySelector('.event .card')!==eventCard) return false;
                        window.setHockeyMediaChunk('next',{HOME:img});
                        window.updateHockey({graphic:'TEAMS',items:[player]});
                        if(document.querySelector('.card .portrait')?.getAttribute('src')!==img) return false;
                        if(window.finishHockeyMedia('next',2)) return false;
                        window.updateHockey({graphic:'LINEUPS',items:[player]});
                        if(document.querySelector('.card .portrait')?.getAttribute('src')!==img) return false;
                        window.setHockeyMediaChunk('missing',{});
                        window.finishHockeyMedia('missing',0);
                        window.updateHockey({graphic:'TEAMS',items:[player]});
                        if(!document.querySelector('.card .photo') || document.querySelector('.card img') ||
                            document.querySelector('.card .name')?.textContent!=='Player') return false;
                        window.updateHockey({graphic:'EVENTS',items:[{...player,title:'GOAL',detail:'Player'}]});
                        if(document.querySelector('.event img') || document.querySelector('.event .detail')?.textContent!=='Player') return false;
                        const ghost='data:image/png;base64,ghost';
                        window.setHockeyMediaChunk('ghost',{PLAYER_FALLBACK:ghost});
                        window.finishHockeyMedia('ghost',1);
                        for(const graphic of ['TEAMS','LINEUPS','EVENTS']) {
                            window.updateHockey({graphic,items:[{...player,title:'GOAL'}]});
                            if(document.querySelector('.card .portrait')?.getAttribute('src')!==ghost) return false;
                        }
                        window.updateHockey({graphic:'EVENTS',items:[
                            {type:'goal',title:'GOAL'},
                            {type:'penalty',title:'PENALTY'}
                        ]});
                        const goalHeight=document.querySelector('.event.goal')?.getBoundingClientRect().height;
                        const penaltyHeight=document.querySelector('.event.penalty')?.getBoundingClientRect().height;
                        if(!goalHeight || !penaltyHeight || Math.abs(goalHeight-penaltyHeight)>1) return false;
                        window.updateHockey({graphic:'EVENTS',items:[{type:'period_start',title:'PERIOD START'}]});
                        return !document.querySelector('.event .card');
                    })()
                """.trimIndent()) { answer.set(it); result.countDown() }
            }
            assertTrue("Overlay script did not finish", result.await(10, TimeUnit.SECONDS))
            assertEquals("true", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun internalWebViewSwitchesAllSevenGraphics() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val result = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue(loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        const base={homeName:'Home',awayName:'Away',homeScore:2,awayScore:1,
                          period:2,clock:'19:40',message:'Test message',
                          penalties:[{side:'HOME',minutes:1,seconds:10,remaining:true}],
                          items:[{side:'HOME',name:'Player',number:'7',title:'GOAL',type:'goal'}]};
                        window.updateHockey({...base,graphic:'START'});
                        if(!document.querySelector('.start-message')?.textContent.includes('Test message')) return false;
                        for(const g of ['STANDBY','END']) {
                          window.updateHockey({...base,graphic:g});
                          if(!document.querySelector('.center')?.textContent.includes('Test message')) return false;
                        }
                        window.updateHockey({...base,graphic:'SCOREBOARD'});
                        if(document.querySelectorAll('#score .scorecell').length!==2 ||
                           !document.querySelector('#score .clock')?.textContent.includes('19:40') ||
                           document.querySelectorAll('.penalty').length!==1) return false;
                        for(const g of ['TEAMS','LINEUPS']) {
                          window.updateHockey({...base,graphic:g});
                          if(document.querySelectorAll('.card').length!==1 ||
                             document.querySelector('#score')) return false;
                        }
                        window.updateHockey({...base,graphic:'EVENTS'});
                        return document.querySelectorAll('.event.goal').length===1 &&
                            !document.querySelector('.card');
                    })()
                """.trimIndent()) { answer.set(it); result.countDown() }
            }
            assertTrue(result.await(10, TimeUnit.SECONDS))
            assertEquals("true", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun allGraphicsShowCorrectTeamLogosAndMissingImageFallbacks() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val done = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue("Overlay page did not load", loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        const home='data:image/png;base64,home', away='data:image/png;base64,away';
                        const base={homeName:'Home Team',awayName:'Away Team',homeScore:2,awayScore:1,
                          message:'Test message',items:[]};
                        for(const [version,images] of [
                          ['none',{}],['home',{HOME:home}],['away',{AWAY:away}],
                          ['both',{HOME:home,AWAY:away}]
                        ]) {
                          window.setHockeyMediaChunk(version,images);
                          if(!window.finishHockeyMedia(version,Object.keys(images).length)) return version+': media';
                          for(const graphic of ['START','STANDBY','END','SCOREBOARD','TEAMS','LINEUPS','EVENTS']) {
                            window.updateHockey({...base,graphic});
                            const selector=graphic==='START'?'.start-crest':['STANDBY','END'].includes(graphic)?'.standby-crest':
                              graphic==='SCOREBOARD'?'#score .team-logo':'.team-title';
                            const slots=[...document.querySelectorAll(selector)];
                            if(slots.length!==2) return version+' '+graphic+': missing teams';
                            for(const side of ['HOME','AWAY']) {
                              const slot=slots.find(element=>element.dataset.side===side);
                              if(!slot) return version+' '+graphic+': missing '+side;
                              const image=slot.querySelector('img');
                              if((image?.getAttribute('src')||null)!==(images[side]||null))
                                return version+' '+graphic+': wrong image '+side;
                              if(!image && !['START','STANDBY','END'].includes(graphic) && !slot.textContent.includes(graphic==='SCOREBOARD'?side:
                                  side==='HOME'?'Home Team':'Away Team'))
                                return version+' '+graphic+': missing fallback '+side;
                            }
                            if(['STANDBY','END'].includes(graphic)) {
                              const footer=document.querySelector('.standby-footer');
                              const rect=footer.getBoundingClientRect();
                              const children=[...footer.children];
                              if(children[0].dataset.side!=='HOME' || children[2].dataset.side!=='AWAY' ||
                                 !children[1].textContent.includes('Home Team') || !children[1].textContent.includes('Away Team'))
                                return version+': standby order';
                              if(Math.abs((rect.left+rect.right)/2-960)>1 ||
                                 parseFloat(getComputedStyle(footer).fontSize)!==52) return version+': standby size or center';
                              if([...footer.querySelectorAll('img')].some(img=>img.getBoundingClientRect().width!==112))
                                return version+': standby logo size';
                            }
                            if(graphic==='START' && (!document.querySelector('.start-names')?.textContent.includes('Home Team') ||
                                !document.querySelector('.start-names')?.textContent.includes('Away Team')))
                              return version+': missing matchup';
                            if(graphic==='START') {
                              const left=slots.find(element=>element.dataset.side==='HOME').getBoundingClientRect();
                              const right=slots.find(element=>element.dataset.side==='AWAY').getBoundingClientRect();
                              const center=document.querySelector('.start-names').getBoundingClientRect();
                              if(left.right>center.left || center.right>right.left) return version+': start overlap';
                              if(left.left<180 || right.right>1740) return version+': crest margin';
                              if(parseFloat(getComputedStyle(document.querySelector('.start-names')).fontSize)!==72)
                                return version+': start text size';
                            }
                            if(graphic==='EVENTS' && !document.querySelector('.heading')?.textContent.includes('GAME EVENTS'))
                              return version+': missing events heading';
                          }
                        }
                        window.updateHockey({...base,graphic:'START',broadcasterName:'Broadcaster',
                          broadcasterLogoDataUrl:'data:image/png;base64,brand',startMessage:''});
                        if(document.querySelector('.start-brand img')?.getAttribute('src')!=='data:image/png;base64,brand' ||
                           !document.querySelector('.presenter')?.textContent.includes('Broadcaster') ||
                           document.querySelector('.start-message')) return 'start branding';
                        window.updateHockey({...base,graphic:'START',startMessage:'Puck drop'});
                        if(document.querySelector('.start-message')?.textContent!=='Puck drop') return 'start message';
                        for(const graphic of ['STANDBY','END']) {
                          window.updateHockey({...base,graphic,broadcasterName:'Broadcaster',
                            broadcasterLogoDataUrl:'data:image/png;base64,brand',
                            homeName:'A very long home team name '.repeat(8),
                            awayName:'A very long away team name '.repeat(8)});
                          const footer=document.querySelector('.standby-footer').getBoundingClientRect();
                          const brand=document.querySelector('.standby-brand').getBoundingClientRect();
                          if(brand.bottom>footer.top || Math.abs((footer.left+footer.right)/2-960)>1 ||
                             document.querySelectorAll('.standby-score').length!==2)
                            return graphic+': branded footer overlaps or loses scores';
                          const row=[...document.querySelector('.standby-footer').children];
                          if(row.length!==5 || !row[0].classList.contains('standby-broadcaster-logo') ||
                             row[1].dataset.side!=='HOME' || !row[2].classList.contains('standby-match') ||
                             row[3].dataset.side!=='AWAY' || !row[4].classList.contains('standby-broadcaster-logo') ||
                             row[0].getAttribute('src')!=='data:image/png;base64,brand' ||
                             row[4].getAttribute('src')!=='data:image/png;base64,brand')
                            return graphic+': broadcaster logo order';
                          window.updateHockey({...base,graphic,broadcasterLogoDataUrl:'',broadcasterName:'Broadcaster'});
                          if(document.querySelectorAll('.standby-broadcaster-logo').length!==0 ||
                             document.querySelector('.standby-brand')?.textContent!=='Broadcaster')
                            return graphic+': missing broadcaster fallback';
                        }
                        return 'ok';
                    })()
                """.trimIndent()) { answer.set(it); done.countDown() }
            }
            assertTrue("Overlay script did not finish", done.await(10, TimeUnit.SECONDS))
            assertEquals("\"ok\"", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun scoreboardLogoSlotsRemainAlignedWhenMediaIsMissing() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val done = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue("Overlay page did not load", loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        const logo='data:image/png;base64,AA==';
                        for(const [version,images] of [
                            ['none',{}],['home',{HOME:logo}],['away',{AWAY:logo}],
                            ['both',{HOME:logo,AWAY:logo}]
                        ]) {
                            window.setHockeyMediaChunk(version,images);
                            window.finishHockeyMedia(version,Object.keys(images).length);
                            window.updateHockey({graphic:'SCOREBOARD',homeScore:2,awayScore:1,
                                broadcasterLogoDataUrl:'data:image/png;base64,brand',scoreboardText:'example.test'});
                            const slots=[...document.querySelectorAll('#score .team-logo')];
                            const scores=[...document.querySelectorAll('#score .scorecell')];
                            const brand=document.querySelector('#score .score-brand');
                            const footer=document.querySelector('#scoreFooter');
                            if(brand.querySelector('img')?.getAttribute('src')!=='data:image/png;base64,brand' ||
                               footer.textContent!=='example.test' || document.querySelector('.footer') ||
                               document.querySelector('.brand')) return version+': scoreboard branding';
                            const panel=document.querySelector('#score').getBoundingClientRect();
                            const br=brand.getBoundingClientRect(), fr=footer.getBoundingClientRect();
                            if(br.left!==panel.left+3 || br.height!==114 || fr.top!==panel.bottom ||
                               fr.left!==panel.left || fr.right!==panel.right) return version+': scoreboard layout';
                            if(slots.length!==2 || scores.length!==2) return version+': missing rows';
                            for(let i=0;i<2;i++) {
                                const side=i===0?'HOME':'AWAY';
                                if(slots[i].dataset.side!==side) return version+': wrong side';
                                if(!!slots[i].querySelector('img')!==!!images[side])
                                    return version+': wrong logo '+side;
                                if(!images[side] && slots[i].textContent!==side)
                                    return version+': missing label '+side;
                                const a=slots[i].getBoundingClientRect(), b=scores[i].getBoundingClientRect();
                                if(Math.abs((a.top+a.bottom)-(b.top+b.bottom))>2)
                                    return version+': misaligned '+side;
                            }
                            if(scores[0].textContent!=='2' || scores[1].textContent!=='1')
                                return version+': wrong score';
                        }
                        window.updateHockey({graphic:'SCOREBOARD',broadcasterLogoDataUrl:'',scoreboardText:''});
                        if(document.querySelector('#score .score-brand img') ||
                           document.querySelector('#scoreFooter').textContent!=='')
                            return 'empty branding';
                        return 'ok';
                    })()
                """.trimIndent()) { answer.set(it); done.countDown() }
            }
            assertTrue("Scoreboard script did not finish", done.await(10, TimeUnit.SECONDS))
            assertEquals("\"ok\"", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun scoreboardWrapsMultiplePenaltiesInsideTheVisibleOutput() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val done = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY)
            )
            webView.layout(0, 0, 1920, 1080)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue("Overlay page did not load", loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        for(const count of [1,8,12,24]) {
                            const penalties=Array.from({length:count},(_,i)=>({
                                side:i%2?'AWAY':'HOME',jerseyNumber:String(i+1),minutes:1,seconds:i,remaining:true
                            }));
                            window.updateHockey({graphic:'SCOREBOARD',homeName:'Home',awayName:'Away',penalties});
                            const root=document.querySelector('#root').getBoundingClientRect();
                            const footer=document.querySelector('#scoreFooter').getBoundingClientRect();
                            const items=[...document.querySelectorAll('.penalties .penalty')];
                            const expectedCount=Math.min(2,Math.ceil(count/2))+Math.min(2,Math.floor(count/2));
                            if(items.length!==expectedCount) return count+': incorrect count';
                            for(let i=0;i<items.length;i++) {
                                const rect=items[i].getBoundingClientRect();
                                if(rect.left<footer.right || rect.right>root.right || rect.top<root.top ||
                                   rect.bottom>root.bottom) return count+': clipped or overlapping '+i;
                                if(!/^#\d+\s+1:\d{2}$/.test(items[i].textContent))
                                    return count+': wrong text '+i;
                            }
                        }
                        return 'ok';
                    })()
                """.trimIndent()) { answer.set(it); done.countDown() }
            }
            assertTrue("Penalty layout script did not finish", done.await(10, TimeUnit.SECONDS))
            assertEquals("\"ok\"", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }

    @Test fun teamsAndLineupsKeepUnequalRostersVisibleUnderTheirHeadings() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val loaded = CountDownLatch(1)
        val result = CountDownLatch(1)
        val answer = AtomicReference<String>()
        lateinit var webView: WebView
        instrumentation.runOnMainSync {
            webView = WebView(instrumentation.targetContext)
            webView.settings.javaScriptEnabled = true
            webView.settings.allowFileAccess = true
            webView.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(1920, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY)
            )
            webView.layout(0, 0, 1920, 1080)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { loaded.countDown() }
            }
            webView.loadUrl("file:///android_asset/hockey.html")
        }
        try {
            assertTrue("Overlay page did not load", loaded.await(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                webView.evaluateJavascript("""
                    (function() {
                        for (const graphic of ['TEAMS','LINEUPS']) for (const [homeCount,awayCount] of [[1,1],[1,20],[20,1],[20,20],[23,23],[0,9],[9,0]]) {
                            const items=[
                                ...Array.from({length:homeCount},(_,i)=>({side:'HOME',name:'Home '+i})),
                                ...Array.from({length:awayCount},(_,i)=>({side:'AWAY',name:'Away '+i}))
                            ];
                            window.updateHockey({graphic,homeName:'Home',awayName:'Away',items});
                            const grid=document.querySelector('.cards').getBoundingClientRect();
                            const cards=[...document.querySelectorAll('.card')];
                            if(cards.length!==items.length) return 'wrong count';
                            for(let i=0;i<cards.length;i++) {
                                const rect=cards[i].getBoundingClientRect();
                                if(rect.width<=0 || rect.height<=0 || rect.top<grid.top-1 ||
                                   rect.bottom>grid.bottom+1 || rect.left<grid.left-1 ||
                                   rect.right>grid.right+1) return 'clipped '+homeCount+','+awayCount+':'+i;
                                if(items[i].side==='HOME' && rect.right>grid.left+grid.width/2+1)
                                    return 'home on away side '+homeCount+','+awayCount+':'+i;
                                if(items[i].side==='AWAY' && rect.left<grid.left+grid.width/2-1)
                                    return 'away on home side '+homeCount+','+awayCount+':'+i;
                            }
                        }
                        return 'ok';
                    })()
                """.trimIndent()) { answer.set(it); result.countDown() }
            }
            assertTrue("Layout script did not finish", result.await(10, TimeUnit.SECONDS))
            assertEquals("\"ok\"", answer.get())
        } finally {
            instrumentation.runOnMainSync { webView.destroy() }
        }
    }
}

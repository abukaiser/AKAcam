package com.abukaiser.akacam

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

private const val REPOSITORY = "abukaiser/AKAcam-realease"
private const val RELEASES = "https://github.com/$REPOSITORY/releases"
private const val INDEX = "https://raw.githubusercontent.com/$REPOSITORY/main/updates.json"
private const val API = "https://api.github.com/repos/$REPOSITORY/releases?per_page=30"
private const val APK = "AKAcam-release.apk"
private const val LIMIT = 200L*1024*1024
private const val DAY = 86_400_000L

internal data class UpdateMetadata(val code:Long,val version:String,val hash:String)
private val marker=Regex("<!-- AKACAM_UPDATE code=([1-9][0-9]{0,9}) version=([A-Za-z0-9._-]{1,40}) sha256=([a-f0-9]{64}) -->")
internal fun parseUpdateMetadata(body:String):UpdateMetadata? {
    val tags=marker.findAll(body).toList()
    if(tags.size!=1)return null
    val m=tags.single()
    val code=m.groupValues[1].toLongOrNull() ?: return null
    if(code>Int.MAX_VALUE)return null
    return UpdateMetadata(code,m.groupValues[2],m.groupValues[3])
}
internal fun updateTagValid(tag:String)=Regex("(preview-[1-9][0-9]*|v[A-Za-z0-9._-]{1,60})").matches(tag)
internal data class AppRelease(val tag:String,val title:String,val body:String,val meta:UpdateMetadata?,val size:Long,val apkReady:Boolean) {
    val link:String get()="$RELEASES/tag/$tag"
    val download:String get()="$RELEASES/download/$tag/$APK"
}
internal fun selectAppUpdate(releases:List<AppRelease>,installed:Long):AppRelease? =
    releases.filter{it.apkReady && it.meta!=null && it.meta.code>installed && updateTagValid(it.tag)}
        .maxWithOrNull(compareBy<AppRelease>{it.meta!!.code}.thenBy{it.tag})

private fun digestHex(bytes:ByteArray)=bytes.joinToString(""){String.format(Locale.US,"%02x",it.toInt() and 255)}
private fun trusted(url:URL):Boolean = url.protocol=="https" && url.port in listOf(-1,443) && url.userInfo==null &&
    url.host.lowercase(Locale.US) in setOf("api.github.com","raw.githubusercontent.com","github.com","release-assets.githubusercontent.com","objects.githubusercontent.com","github-releases.githubusercontent.com")

private fun connect(address:String):HttpURLConnection {
    var url=URL(address)
    repeat(6) {
        check(trusted(url)){"Unexpected download host"}
        val c=url.openConnection() as HttpURLConnection
        c.instanceFollowRedirects=false;c.connectTimeout=15000;c.readTimeout=20000
        c.setRequestProperty("User-Agent","AKAcam-Update")
        c.setRequestProperty("Accept",when(url.host){"api.github.com"->"application/vnd.github+json";"raw.githubusercontent.com"->"application/json, text/plain";else->"application/octet-stream"})
        if(url.host in setOf("api.github.com","raw.githubusercontent.com")){c.useCaches=false;c.setRequestProperty("Cache-Control","no-cache")}
        try {
            val status=c.responseCode
            if(status in listOf(301,302,303,307,308)){
                val location=c.getHeaderField("Location") ?: error("Invalid redirect")
                url=URL(url,location);c.disconnect()
            } else {
                check(status==200){"GitHub returned HTTP $status"}
                return c
            }
        }catch(e:Throwable){c.disconnect();throw e}
    }
    error("Too many redirects")
}

private suspend fun loadReleases():List<AppRelease> = withContext(Dispatchers.IO) {
    try {
        fetchReleaseList(INDEX)
    }catch(e:CancellationException){throw e}
    catch(indexError:Exception){
        try {fetchReleaseList(API)}catch(e:CancellationException){throw e}
        catch(apiError:Exception){error("Update service unavailable. Index: ${indexError.localizedMessage}; API: ${apiError.localizedMessage}. Open releases in your browser.")}
    }
}

private suspend fun fetchReleaseList(address:String):List<AppRelease> = coroutineScope {
    val c=connect(address)
    try {
        val bytes=java.io.ByteArrayOutputStream()
        c.inputStream.use { input->
            val buf=ByteArray(8192)
            while(true){ensureActive();val n=input.read(buf);if(n<0)break;check(bytes.size()+n<=2_000_000){"Release list too large"};bytes.write(buf,0,n)}
        }
        val array=JSONArray(bytes.toString("UTF-8"))
        val releases=buildList {
            for(i in 0 until array.length()){
                val item=array.optJSONObject(i) ?: continue
                val tag=item.optString("tag_name")
                if(item.optBoolean("draft") || !updateTagValid(tag))continue
                val body=item.optString("body")
                val assets=item.optJSONArray("assets") ?: continue
                var size=0L
                for(j in 0 until assets.length()){
                    val a=assets.optJSONObject(j) ?: continue
                    if(a.optString("name")==APK && a.optString("state")=="uploaded" &&
                        a.optString("browser_download_url")=="$RELEASES/download/$tag/$APK")size=a.optLong("size",0)
                }
                add(AppRelease(tag,item.optString("name",tag),marker.replace(body,"").trim(),parseUpdateMetadata(body),size,size in 1..LIMIT))
            }
        }
        check(releases.any{it.apkReady && it.meta!=null}){"No verified release metadata returned"}
        releases
    }finally{c.disconnect()}
}

@Suppress("DEPRECATION")
internal class AppUpdates(private val activity:ComponentActivity) {
    private val prefs=activity.getSharedPreferences("akacam_updates",0)
    private val pm=activity.packageManager
    private val installed:PackageInfo get()=pm.getPackageInfo(activity.packageName,PackageManager.GET_SIGNING_CERTIFICATES)
    val currentVersion:String get()=installed.versionName ?: "Unknown"
    private val currentCode:Long get()=installed.longVersionCode
    var automatic by mutableStateOf(prefs.getBoolean("automatic",true));private set
    var checking by mutableStateOf(false);private set
    var status by mutableStateOf("Check GitHub for the latest signed update.");private set
    var history by mutableStateOf(emptyList<AppRelease>());private set
    var available by mutableStateOf<AppRelease?>(null);private set
    var progress by mutableIntStateOf(-1);private set
    var readyFile by mutableStateOf<File?>(null);private set
    private var downloadJob:Job?=null

    fun changeAutomatic(value:Boolean){automatic=value;prefs.edit().putBoolean("automatic",value).apply();if(value)checkAutomatically()}
    fun checkAutomatically(){
        val now=System.currentTimeMillis()
        val last=prefs.getLong("lastCheck",0)
        if(automatic && (now-last>=DAY || now<last))check()
    }
    fun check(){
        if(checking || progress>=0)return
        checking=true;status="Checking GitHub…"
        prefs.edit().putLong("lastCheck",System.currentTimeMillis()).apply()
        activity.lifecycleScope.launch {
            try {
                val releases=loadReleases()
                history=releases
                val next=selectAppUpdate(releases,currentCode)
                if(available?.meta!=next?.meta){readyFile?.delete();readyFile=null}
                available=next
                status=if(next!=null)"Version ${next.meta!!.version} is available." else "You have the latest published update."
            } catch(e:CancellationException){throw e}
            catch(e:Exception){status="Check failed. ${e.localizedMessage ?: "Try again later."}"}
            finally{checking=false}
        }
    }
    private fun signers(info:PackageInfo):Set<String> =
        info.signingInfo?.apkContentsSigners?.map{digestHex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))}?.toSet().orEmpty()

    private fun verify(file:File,release:AppRelease) {
        val meta=requireNotNull(release.meta)
        val archive=pm.getPackageArchiveInfo(file.absolutePath,PackageManager.GET_SIGNING_CERTIFICATES)
            ?: error("Not a valid APK")
        check(archive.packageName==activity.packageName){"Wrong application package"}
        check(archive.longVersionCode==meta.code && archive.longVersionCode>currentCode && archive.versionName==meta.version){"Unexpected or older app version"}
        val expected=signers(installed)
        check(expected.isNotEmpty() && signers(archive)==expected){"Signing certificate mismatch"}
    }

    fun download() {
        val next=available ?: return
        val meta=next.meta ?: return
        if(checking || progress>=0 || readyFile!=null)return
        progress=0;status="Downloading version ${meta.version}…"
        downloadJob=activity.lifecycleScope.launch {
            var temp:File?=null
            try {
                val dir=File(activity.cacheDir,"updates").apply{mkdirs()}
                val destination=File(dir,"verified.apk")
                val partial=File(dir,"download.part.apk")
                temp=partial
                withContext(Dispatchers.IO){
                    destination.delete();partial.delete()
                    check(dir.usableSpace>next.size*2+10_000_000L){"Not enough free space"}
                    val c=connect(next.download)
                    try {
                        val expected=next.size
                        val md=MessageDigest.getInstance("SHA-256")
                        var total=0L
                        c.inputStream.use { input->partial.outputStream().buffered().use { output->
                            val buf=ByteArray(64*1024)
                            while(true){
                                ensureActive();val n=input.read(buf);if(n<0)break
                                total+=n;check(total<=expected && total<=LIMIT){"Unexpected download size"}
                                md.update(buf,0,n);output.write(buf,0,n)
                                val p=(total*100/expected).toInt()
                                if(p!=progress)withContext(Dispatchers.Main){progress=p.coerceIn(0,99)}
                            }
                        }}
                        check(total==expected && digestHex(md.digest())==meta.hash){"APK checksum mismatch"}
                        verify(partial,next)
                        check(partial.renameTo(destination)){"Unable to prepare APK"}
                    }finally{c.disconnect()}
                }
                readyFile=destination;temp=null;status="Verified download ready. Tap Install update."
            }catch(e:CancellationException){status="Download cancelled.";throw e}
            catch(e:Exception){status="Download failed: ${e.localizedMessage ?: "Try again."}"}
            finally{temp?.delete();progress=-1}
        }
    }
    fun cancel(){downloadJob?.cancel()}
    fun install() {
        val file=readyFile ?: return
        val release=available ?: return
        if(!file.exists()){readyFile=null;status="Download expired. Download again.";return}
        try {
            if(!pm.canRequestPackageInstalls()){
                status="Allow installs from AKAcam, return here, then tap Install update again."
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:${activity.packageName}")))
                return
            }
            // Private file was checksum- and signer-verified before this explicit user action.
            verify(file,release)
            val uri=FileProvider.getUriForFile(activity,"${activity.packageName}.updates",file)
            val intent=Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply{clipData=ClipData.newRawUri("AKAcam update",uri)}
            activity.startActivity(intent)
            status="Confirm the update in Android's installer."
        }catch(e:Exception){status="Unable to open installer: ${e.localizedMessage ?: "Try again."}"}
    }
    fun share(){
        val link=available?.link ?: RELEASES
        activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"Download AKAcam: $link"),"Share AKAcam"))
    }
    fun openReleases(){activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(RELEASES)))}
    fun openHistory(){activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/abukaiser/AKAcam#readme")))}
    fun openRelease(release:AppRelease){activity.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(release.link)))}
}

@Composable
internal fun UpdateScreen(updates:AppUpdates,onClose:()->Unit) {
    var showHistory by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf(false)}
    val gold=Color(0xFFE4C28A)
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(modifier=Modifier.fillMaxSize(),color=Color(0xFF0C0C0C),contentColor=Color.White) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={if(showHistory)showHistory=false else onClose()}){Text("‹ Back",color=gold)}
                    Text(if(showHistory)"Version history" else "Updates",color=Color.White,fontSize=22.sp,fontWeight=FontWeight.SemiBold,modifier=Modifier.weight(1f))
                    if(updates.checking) CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp,color=gold)
                }
                Spacer(Modifier.height(12.dp))
                if(showHistory){
                    Text("Published signed releases",color=Color.LightGray)
                    if(updates.history.isEmpty())TextButton(onClick={updates.check()},enabled=!updates.checking){Text("Load releases")}
                    updates.history.forEach{release->
                        Column(Modifier.fillMaxWidth().padding(vertical=9.dp)){
                            Text(release.meta?.let{"Version ${it.version} · ${release.tag}"} ?: release.title,color=gold,fontWeight=FontWeight.Medium)
                            Text(release.body.ifBlank{"See release details."}.take(1000),fontSize=13.sp,color=Color.LightGray)
                            TextButton(onClick={updates.openRelease(release)}){Text("View on GitHub")}
                            HorizontalDivider(color=Color(0xFF303030))
                        }
                    }
                    TextButton(onClick={updates.openHistory()}){Text("Full changelog on GitHub")}
                } else {
                    Surface(shape=RoundedCornerShape(16.dp),color=Color(0xFF1A1A1A),contentColor=Color.White){
                        Column {
                            UpdateRow("↻","Check for updates","Installed version ${updates.currentVersion}",gold,enabled=!updates.checking && updates.progress<0){updates.check()}
                            HorizontalDivider(color=Color(0xFF303030))
                            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically){
                                Box(Modifier.size(40.dp).background(Color(0xFF332D24),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){Text("◷",fontSize=23.sp,color=gold)}
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)){
                                    Text("Check automatically",color=Color.White,fontWeight=FontWeight.Medium)
                                    Text("Daily on app launch. Downloads require approval.",color=Color.LightGray,fontSize=13.sp)
                                }
                                Switch(checked=updates.automatic,onCheckedChange=updates::changeAutomatic,colors=SwitchDefaults.colors(checkedThumbColor=Color(0xFF211B12),checkedTrackColor=gold,uncheckedThumbColor=Color(0xFFC7C7C7),uncheckedTrackColor=Color(0xFF333333)))
                            }
                            HorizontalDivider(color=Color(0xFF303030))
                            UpdateRow("≡","Version history","Changes in published releases",gold){showHistory=true;if(updates.history.isEmpty())updates.check()}
                            HorizontalDivider(color=Color(0xFF303030))
                            UpdateRow("↗","Send the app","Share the official download link",gold){updates.share()}
                        }
                    }
                    Spacer(Modifier.height(20.dp))
                    Text(updates.status,color=Color.LightGray,fontSize=14.sp)
                    TextButton(onClick=updates::openReleases){Text("Open official releases in browser",color=gold)}
                    val available=updates.available
                    if(available!=null){
                        Spacer(Modifier.height(12.dp))
                        Text("Version ${available.meta!!.version} · ${String.format(Locale.US,"%.1f",available.size/1_000_000.0)} MB",color=gold,fontWeight=FontWeight.SemiBold)
                        Text(available.body.take(800),fontSize=13.sp,color=Color.LightGray)
                    }
                    if(updates.progress>=0){
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(progress={updates.progress/100f},modifier=Modifier.fillMaxWidth(),color=gold)
                        Text("${updates.progress}%",color=Color.White)
                        TextButton(onClick=updates::cancel){Text("Cancel download")}
                    } else if(updates.readyFile!=null){
                        Button(onClick=updates::install,modifier=Modifier.fillMaxWidth()){Text("Install update")}
                    } else if(available!=null){
                        Button(onClick={confirm=true},enabled=!updates.checking,modifier=Modifier.fillMaxWidth()){Text("Download update")}
                    }
                }
            }
        }
        if(confirm) AlertDialog(onDismissRequest={confirm=false},containerColor=Color(0xFF1A1A1A),titleContentColor=Color.White,textContentColor=Color.LightGray,title={Text("Download signed update?",color=Color.White)},
            text={Text("Download the APK from the official AKAcam-realease repository. Confirm installation separately in Android.",color=Color.LightGray)},
            confirmButton={TextButton(onClick={confirm=false;updates.download()}){Text("Download",color=gold)}},
            dismissButton={TextButton(onClick={confirm=false}){Text("Cancel",color=gold)}})
    }
}

@Composable
private fun UpdateRow(symbol:String,title:String,subtitle:String,gold:Color,enabled:Boolean=true,onClick:()->Unit){
    Row(Modifier.fillMaxWidth().clickable(enabled=enabled,onClick=onClick).padding(16.dp),verticalAlignment=Alignment.CenterVertically){
        Box(Modifier.size(40.dp).background(Color(0xFF332D24),RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){Text(symbol,fontSize=24.sp,color=gold)}
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)){Text(title,color=if(enabled)Color.White else Color(0xFFB0B0B0),fontWeight=FontWeight.Medium);Text(subtitle,fontSize=13.sp,color=Color.LightGray)}
        Text("›",fontSize=26.sp,color=Color.LightGray)
    }
}

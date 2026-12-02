package com.example.smart_insole_gait_app

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.*
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.zip.*

internal class SessionVault private constructor(ctx:Context) {
    val root=File(ctx.noBackupFilesDir,"sessions")
    private val db=SQLiteDatabase.openOrCreateDatabase(File(ctx.noBackupFilesDir,"sessions.sqlite3"),null)
    private val key:SecretKey by lazy {
        val alias="smart-insole-session-v1"
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(alias,null) as? SecretKey ?: KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    init {
        db.execSQL("CREATE TABLE IF NOT EXISTS chunks(id INTEGER PRIMARY KEY, session TEXT NOT NULL, stream TEXT NOT NULL,payload BLOB NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS stream_order ON chunks(session,stream,id)")
    }
    fun owns(f:File)=f.parentFile==root
    private fun append(s:String,n:String,data:ByteArray){
        val c=Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE,key);updateAAD((s+"/"+n).toByteArray()) }
        db.insertOrThrow("chunks",null,ContentValues().apply { put("session",s);put("stream",n);put("payload",c.iv+c.doFinal(data)) })
    }
    fun put(s:String,n:String,data:String){
        db.beginTransaction()
        try { db.delete("chunks","session=? AND stream=?",arrayOf(s,n));append(s,n,data.toByteArray());db.setTransactionSuccessful() }
        finally {db.endTransaction()}
    }
    fun writer(s:String,n:String):BufferedWriter=object:OutputStream(){
        val buf=ByteArrayOutputStream()
        override fun write(b:Int){buf.write(b)}
        override fun write(b:ByteArray,off:Int,len:Int){buf.write(b,off,len);if(buf.size()>=65536)flush()}
        override fun flush(){if(buf.size()>0){append(s,n,buf.toByteArray());buf.reset()}}
        override fun close()=flush()
    }.bufferedWriter()
    private fun copy(s:String,n:String,out:OutputStream){
        db.rawQuery("SELECT payload FROM chunks WHERE session=? AND stream=? ORDER BY id",arrayOf(s,n)).use { c ->
            check(c.moveToFirst()){"Data sesi tidak ditemukan"}
            do { val blob=c.getBlob(0);val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(128,blob,0,12));cipher.updateAAD((s+"/"+n).toByteArray())
                out.write(cipher.doFinal(blob,12,blob.size-12))
            } while(c.moveToNext())
        }
    }
    fun text(f:File,n:String):String=if(owns(f))ByteArrayOutputStream().also { copy(f.name,n,it) }.toString("UTF-8") else File(f,n).readText()
    private fun names(sql:String,args:Array<String>)=db.rawQuery(sql,args).use { c -> buildList {while(c.moveToNext())add(c.getString(0))} }
    fun sessions()=names("SELECT session FROM chunks WHERE stream='metadata.json' ORDER BY id DESC LIMIT 100",emptyArray()).map { File(root,it) }
    fun export(f:File,z:ZipOutputStream){for(n in names("SELECT DISTINCT stream FROM chunks WHERE session=?",arrayOf(f.name))){z.putNextEntry(ZipEntry(f.name+"/"+n));copy(f.name,n,z);z.closeEntry()}}
    companion object{
        @Volatile private var instance:SessionVault?=null
        fun get(c:Context)=instance ?: synchronized(this){instance ?: SessionVault(c.applicationContext).also { instance=it }}
    }
}

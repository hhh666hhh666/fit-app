package com.fitapp.nativeapp

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*

internal val Context.options by preferencesDataStore("fit-options")

@Entity(tableName="records",primaryKeys=["owner","name"])
data class LocalRecord(val owner:String, val name:String, val value:String)

@Dao
interface Records {
    @Query("SELECT value FROM records WHERE owner=:owner AND name=:name")
    suspend fun load(owner:String,name:String):String?
    @Query("SELECT value FROM records WHERE owner=:owner AND name LIKE 'diary.draft.%'")
    suspend fun diaryDrafts(owner:String):List<String>
    @Query("SELECT EXISTS(SELECT 1 FROM records WHERE owner=:owner AND name LIKE 'pending.meal.%')")
    suspend fun hasPendingMeal(owner:String):Boolean
    @Insert(onConflict=OnConflictStrategy.REPLACE)
    suspend fun put(record:LocalRecord)
    @Query("DELETE FROM records WHERE owner=:owner AND name=:name")
    suspend fun remove(owner:String,name:String)
    @Query("DELETE FROM records WHERE owner=:owner")
    suspend fun erase(owner:String)
    @Query("DELETE FROM records WHERE owner=:owner AND name LIKE 'cache:%'")
    suspend fun expire(owner:String)
}

@Database(entities=[LocalRecord::class],version=1,exportSchema=false)
abstract class LocalData:RoomDatabase() {
    abstract fun records():Records
}

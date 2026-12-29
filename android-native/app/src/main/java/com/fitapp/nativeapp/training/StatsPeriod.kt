package com.fitapp.nativeapp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive

// 同一页面、账号、日期和刷新版本内共享读取。切换只取消等待，切回时复用未完成的请求。
internal class StatsPeriodReads(
    private val scope: CoroutineScope,
    private val ready: MutableMap<String, TrainingStatsData> = mutableMapOf(),
    private val load: suspend (String) -> TrainingStatsData
) {
    private val pending = mutableMapOf<String, Deferred<Result<TrainingStatsData>>>()

    operator fun get(period: String) = ready[period]

    suspend fun read(period: String): TrainingStatsData {
        ready[period]?.let { return it }
        val request = pending.getOrPut(period) {
            // 先登记请求再启动。即使等候者切走，回包也只更新自己的周期，失败后可重新发起。
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    val data = load(period)
                    ensureActive()
                    ready[period] = data
                    Result.success(data)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                } finally {
                    pending.remove(period)
                }
            }
        }
        return request.await().getOrThrow()
    }
}

// 近四周和个人纪录与周期无关。次数、时长只能来自当前周期。
internal data class StatsPeriodFrame(val period: String, val revision: Int, val data: TrainingStatsData) {
    fun preview(revision: Int, pullRevision: Int): StatsPeriodFrame? = when {
        this.revision == revision -> this
        revision == pullRevision && this.revision == revision - 1 -> copy(revision = revision)
        else -> null
    }

    fun totals(selected: String) = data.takeIf { selected == period }
}

package com.fitapp.nativeapp

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class LoginState(
    val register:Boolean=false, val name:String="", val waiting:Boolean=false, val error:String=""
)

internal class LoginViewModel:ViewModel() {
    private val current=MutableStateFlow(LoginState())
    val state=current.asStateFlow()

    fun mode(register:Boolean) {
        if(!current.value.waiting) current.value=current.value.copy(register=register,error="")
    }

    fun name(value:String) {
        if(!current.value.waiting) current.value=current.value.copy(name=value.take(32),error="")
    }

    fun submit(app:FitApp,password:String) {
        val input=current.value
        if(input.waiting || app.userId!=0L) return
        if(!input.name.trim().matches(Regex("[a-zA-Z0-9_]{3,32}")) || password.length !in 6..64) {
            current.value=input.copy(error="请检查用户名格式，密码需为 6–64 位")
            return
        }
        current.value=input.copy(waiting=true,error="")
        viewModelScope.launch {
            try {
                val body=json("username" to input.name.trim(),"password" to password)
                val result=app.post(if(input.register)"/auth/register" else "/auth/login",body) as Obj
                app.login(result)
                current.value=LoginState()
            } catch(e:CancellationException) {
                current.value=input.copy(waiting=false)
                throw e
            } catch(e:Exception) {
                current.value=input.copy(waiting=false,error=(e as? ApiError)?.message
                    ?: "登录未完成，请检查网络与本机存储后重试")
            }
        }
    }
}

import { createApp } from 'vue'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import 'element-plus/dist/index.css'
import './style.scss'
import brand from '../../frontend/src/static/favicon.svg'
import App from './App.vue'
import { router } from './router'

const icon = document.createElement('link')
icon.rel = 'icon'
icon.href = brand
document.head.append(icon)

createApp(App).use(router).use(ElementPlus, { locale: zhCn }).mount('#app')

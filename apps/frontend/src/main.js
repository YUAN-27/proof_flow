import './ui/fonts.css'
import.meta.glob('./ui/fonts/misans/misans.css', { eager: true })
import './ui/tokens.css'
import './ui/base.css'
import { createApp } from 'vue'
import App from './App.vue'

createApp(App).mount('#app')

package com.example.phoneagent

import android.app.Application

class PhoneAgentApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Memory.load()
        Agent.restore()
        if (Store.resetNotice) {
            Agent.post(Role.WARN, "Android's secure storage was reset, so your saved key and settings were cleared. Please set them up again.")
        }
    }
}

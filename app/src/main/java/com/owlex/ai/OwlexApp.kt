package com.owlex.ai

import android.app.Application
import com.owlex.ai.linux.LinuxEnv
import com.owlex.ai.llm.Chats
import com.owlex.ai.update.UpdateManager

class OwlexApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        LogUploader.init(this)
        UpdateManager.init(this)
        LinuxEnv.init(this)
        com.owlex.ai.llm.Gemini.init(this)
        com.owlex.ai.projects.Projects.init(this)
        Chats.init(this)
        com.owlex.ai.llm.Attachments.init(this)
        com.owlex.ai.mcp.Mcp.init(this)
        com.owlex.ai.llm.Permissions.init(this)
        com.owlex.ai.llm.FileTools.init(this)
        com.owlex.ai.skills.Skills.init(this)
    }
}

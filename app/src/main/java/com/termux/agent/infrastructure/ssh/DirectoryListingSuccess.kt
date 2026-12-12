package com.termux.agent.infrastructure.ssh

data class DirectoryListingSuccess(
    val currentPath: String,
    val subdirectories: List<String>
) : DirectoryListingResult

package com.moode.android.di

import javax.inject.Qualifier

/** Main-thread CoroutineScope that lives as long as the process. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ApplicationScope

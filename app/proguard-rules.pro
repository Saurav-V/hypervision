# WorkManager instantiates workers reflectively.
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
# Custom view referenced from XML.
-keep class dev.iptvplayer.ui.EpgView { <init>(...); }

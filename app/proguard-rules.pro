# kotlinx.serialization (book.json)
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class io.github.archydre.colophon.**$$serializer { *; }
-keepclassmembers class io.github.archydre.colophon.** { *** Companion; kotlinx.serialization.KSerializer serializer(...); }

# PdfBox-Android loads fonts, CMaps and glyph lists by name; jsoup and PDFBox reference optional classes
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.jspecify.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.bouncycastle.**

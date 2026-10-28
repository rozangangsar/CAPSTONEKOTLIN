package com.example.smart_insole_gait_app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val InsoleBlue=Color(0xFF2465E8)
val InsoleInk=Color(0xFF173451)
val InsoleMuted=Color(0xFF61738A)
val InsolePaper=Color(0xFFEDF4FE)
val InsoleSurface=Color(0xFFFBFDFF)
val InsoleTeal=Color(0xFF117B75)
val InsoleError=Color(0xFFB33435)
@OptIn(ExperimentalTextApi::class)
val InsoleDisplay=FontFamily(Font(R.font.fraunces, weight=FontWeight.Medium,
    variationSettings=FontVariation.Settings(FontVariation.weight(500),FontVariation.Setting("opsz",32f))))
@OptIn(ExperimentalTextApi::class)
private val Jakarta=FontFamily(listOf(400,500,600,700).map { weight ->
    Font(R.font.jakarta,weight=FontWeight(weight),variationSettings=FontVariation.Settings(FontVariation.weight(weight)))
})

@Composable fun InsoleTheme(content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=lightColorScheme(primary=InsoleBlue,onPrimary=InsoleSurface,
        primaryContainer=Color(0xFFE6EFFC),onPrimaryContainer=InsoleBlue,
        secondary=InsoleTeal,secondaryContainer=Color(0xFFE6EFFC),onSecondaryContainer=InsoleBlue,
        background=InsolePaper,surface=InsoleSurface,onSurface=InsoleInk,
        onBackground=InsoleInk,surfaceVariant=Color(0xFFE6EFFC),onSurfaceVariant=InsoleMuted,
        outline=Color(0xFFB8C8DE),error=InsoleError), typography=Typography(
        headlineLarge=TextStyle(fontFamily=InsoleDisplay,fontSize=32.sp,fontWeight=FontWeight.Medium,letterSpacing=(-.8).sp),
        headlineMedium=TextStyle(fontFamily=InsoleDisplay,fontSize=28.sp,fontWeight=FontWeight.Medium),
        titleLarge=TextStyle(fontFamily=Jakarta,fontSize=20.sp,fontWeight=FontWeight.Bold),
        titleMedium=TextStyle(fontFamily=Jakarta,fontSize=16.sp,fontWeight=FontWeight.SemiBold),
        titleSmall=TextStyle(fontFamily=Jakarta,fontSize=14.sp,fontWeight=FontWeight.SemiBold),
        bodyLarge=TextStyle(fontFamily=Jakarta,fontSize=14.sp,lineHeight=21.sp),
        bodyMedium=TextStyle(fontFamily=Jakarta,fontSize=12.sp,lineHeight=18.sp),
        bodySmall=TextStyle(fontFamily=Jakarta,fontSize=11.sp,lineHeight=16.sp),
        labelLarge=TextStyle(fontFamily=Jakarta,fontSize=13.sp,fontWeight=FontWeight.SemiBold),
        labelMedium=TextStyle(fontFamily=Jakarta,fontSize=11.sp,fontWeight=FontWeight.Medium),
        labelSmall=TextStyle(fontFamily=Jakarta,fontSize=10.sp)),
        shapes=Shapes(small=RoundedCornerShape(8.dp),medium=RoundedCornerShape(14.dp),large=RoundedCornerShape(18.dp)),content=content)
}

@Composable fun InsoleSection(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit) {
    Surface(modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=InsoleSurface) {
        Column(Modifier.padding(18.dp),content=content)
    }
}

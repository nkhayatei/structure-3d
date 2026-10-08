package com.scan3d.structura

import kotlin.math.sqrt

/** Cheap luminance evidence, independent of JPEG and Android APIs.
 * Low texture alone is not a reason to discard an unobserved viewing direction. */
internal data class PhotoFrameQuality(
    val mean: Double, val contrast: Double, val sharpness: Double,
    val rejection: String?, val signature: FloatArray,
) {
    private val appearanceMean=signature.average()
    private val appearanceContrast=sqrt(signature.sumOf { (it-appearanceMean)*(it-appearanceMean) }/signature.size)
    fun sameAppearance(other: PhotoFrameQuality): Boolean {
        if(signature.size!=other.signature.size)return false
        var difference=0.0;var correlation=0.0
        for(i in signature.indices) {
            val a=signature[i]-appearanceMean;val b=other.signature[i]-other.appearanceMean
            difference+=(signature[i]-other.signature[i]).let { it*it }
            correlation+=a*b
        }
        if(sqrt(difference/signature.size)<2.0)return true
        if(appearanceContrast<8 || other.appearanceContrast<8)return false
        return correlation/(signature.size*appearanceContrast*other.appearanceContrast)>.997
    }

    companion object {
        fun analyze(width:Int,height:Int,y:YuvPlaneSnapshot):PhotoFrameQuality {
            require(width>=8 && height>=8 && y.rowStride>0 && y.pixelStride>0)
            // Fixed central crop includes the selected subject. Average 4x4
            // blocks to reduce sensor noise; do not encode JPEG on the GL thread.
            val w=96;val h=72;val values=FloatArray(w*h)
            var dark=0;var bright=0
            for(row in 0 until h)for(col in 0 until w) {
                val px=(width*(.15+(col+.5)/w*.7)).toInt().coerceIn(1,width-3)
                val py=(height*(.15+(row+.5)/h*.7)).toInt().coerceIn(1,height-3)
                var sum=0
                for(dy in -1..2)for(dx in -1..2)
                    sum+=y.bytes[(py+dy)*y.rowStride+(px+dx)*y.pixelStride].toInt() and 255
                val value=sum/16f;values[row*w+col]=value
                if(value<8)dark++;if(value>249)bright++
            }
            val mean=values.sum().toDouble()/values.size
            var variance=0.0;var gradient=0.0;var lap=0.0
            for(v in values)variance+=(v-mean)*(v-mean)
            for(row in 1 until h-1)for(col in 1 until w-1) {
                val i=row*w+col
                val gx=values[i+1]-values[i-1];val gy=values[i+w]-values[i-w]
                val l=values[i-1]+values[i+1]+values[i-w]+values[i+w]-4*values[i]
                gradient+=gx*gx+gy*gy;lap+=l*l
            }
            val pixels=(w-2)*(h-2);gradient/=pixels;lap/=pixels
            val rejection=when {
                dark>values.size*.98 -> "underexposed"
                bright>values.size*.98 -> "overexposed"
                // Only extreme softness with a real gradient: preserve smooth
                // or low-texture surfaces and unique views near the threshold.
                gradient>20 && lap<1.5 && lap/gradient<.025 -> "severeBlur"
                else -> null
            }
            // Identity uses the full field of view, so changed evidence near
            // the image edge cannot be mistaken for a repeated central crop.
            val signature=FloatArray(48*36)
            for(row in 0 until 36)for(col in 0 until 48) {
                val px=((col+.5)/48*width).toInt().coerceIn(1,width-3)
                val py=((row+.5)/36*height).toInt().coerceIn(1,height-3)
                var sum=0
                for(dy in -1..2)for(dx in -1..2)
                    sum+=y.bytes[(py+dy)*y.rowStride+(px+dx)*y.pixelStride].toInt() and 255
                signature[row*48+col]=sum/16f
            }
            // A white/black subject can still have useful markers or edges
            // outside the center. Only reject exposure when the full field is
            // also nearly uniform, not merely because the crop is bright/dark.
            val finalRejection=if((rejection=="underexposed" || rejection=="overexposed") &&
                signature.maxOrNull()!!-signature.minOrNull()!!>20) null else rejection
            return PhotoFrameQuality(mean,sqrt(variance/values.size),lap,finalRejection,signature)
        }
    }
}

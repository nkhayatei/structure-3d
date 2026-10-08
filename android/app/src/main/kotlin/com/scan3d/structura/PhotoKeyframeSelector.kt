package com.scan3d.structura

/** Bounded streaming viewpoint selection. Keep seed views for target matching;
 * replace a redundant later view only when a new viewpoint improves diversity. */
internal class PhotoKeyframeSelector(private val capacity: Int = 160, private val seeds: Int = 8) {
    // x/y/z position and unit forward vector; camera roll is not a new viewpoint.
    private val views = ArrayList<FloatArray>(capacity)
    private val qualities = ArrayList<PhotoFrameQuality?>(capacity)
    val size: Int get() = synchronized(this) { views.size }
    @Synchronized fun clear() { views.clear();qualities.clear() }

    /** Camera bearings around a preview-estimated target, not measured surface coverage. */
    @Synchronized fun orbitProgress(center: FloatArray): Pair<Int, Double>? {
        if(center.size!=3 || center.any { !it.isFinite() })return null
        val angles=views.mapNotNull { view ->
            val x=(view[0]-center[0]).toDouble();val z=(view[2]-center[2]).toDouble()
            if(kotlin.math.hypot(x,z)<.03)null
            else (kotlin.math.atan2(x,z)+2*Math.PI)%(2*Math.PI)
        }.sorted()
        if(angles.size<3)return null
        val sectors=angles.map { kotlin.math.floor(it/(2*Math.PI)*12).toInt().coerceIn(0,11) }.toSet().size
        var gap=angles.first()+2*Math.PI-angles.last()
        for(i in 1 until angles.size)gap=maxOf(gap,angles[i]-angles[i-1])
        return sectors to gap*180/Math.PI
    }

    private fun distance(a: FloatArray, b: FloatArray): Float {
        var position=0f;var direction=0f
        for(i in 0..2) { val delta=a[i]-b[i];position+=delta*delta }
        for(i in 3..5) { val delta=a[i]-b[i];direction+=delta*delta }
        return position + .0144f*direction // 12 cm angular scale
    }

    @Synchronized fun propose(view: FloatArray, quality: PhotoFrameQuality? = null, preserveEvidence: Boolean = false): Int {
        require(view.size==6 && view.all { it.isFinite() })
        if(quality!=null) {
            // Blur metrics also respond to naturally smooth surfaces. Never
            // discard a unique viewpoint on this metric alone.
            if(quality.rejection!=null && quality.rejection!="severeBlur")return -1
            if(preserveEvidence && views.size<capacity)return views.size
            // Compare with ALL saved views from the beginning, including a
            // return to an earlier angle. Pure rotation/roll is not parallax.
            for(i in views.indices) {
                val old=views[i];var translation=0f;var dot=0f
                for(k in 0..2)translation+=(view[k]-old[k])*(view[k]-old[k])
                for(k in 3..5)dot+=view[k]*old[k]
                val previous=qualities[i] ?: continue
                // A blurred near-repeat adds neither a useful stereo baseline
                // nor sharper evidence. Keep the existing sharp observation;
                // an unobserved direction still survives this metric alone.
                if(quality.rejection=="severeBlur" && previous.rejection==null &&
                    translation<=.0004f && dot>=.99756f && quality.sameAppearance(previous) &&
                    previous.sharpness>=quality.sharpness)return -1
                if(translation<=.000064f && dot>=.99863f && quality.sameAppearance(previous)) {
                    // A sharper photo may improve that view. Protect the first
                    // seed images; append the improvement when space exists.
                    if(quality.sharpness>maxOf(previous.sharpness*1.35,previous.sharpness+5))
                        return if(i>=seeds)i else if(views.size<capacity)views.size else -1
                    return -1
                }
            }
        }
        if(views.size<capacity)return views.size
        var candidateNearest=Float.POSITIVE_INFINITY
        for(existing in views)candidateNearest=minOf(candidateNearest,distance(view,existing))
        if(candidateNearest<.0001f)return -1 // less than 1 cm equivalent diversity
        var redundant=-1;var smallest=Float.POSITIVE_INFINITY
        for(i in seeds until views.size) {
            var nearest=Float.POSITIVE_INFINITY
            for(j in views.indices)if(i!=j)nearest=minOf(nearest,distance(views[i],views[j]))
            if(nearest<smallest) { smallest=nearest;redundant=i }
        }
        return if(candidateNearest>smallest*1.2f)redundant else -1
    }

    @Synchronized fun commit(slot: Int, view: FloatArray, quality: PhotoFrameQuality? = null) {
        require(slot in 0..views.size && slot<capacity)
        if(slot==views.size) { views.add(view.copyOf());qualities.add(quality) }
        else { views[slot]=view.copyOf();qualities[slot]=quality }
    }
}

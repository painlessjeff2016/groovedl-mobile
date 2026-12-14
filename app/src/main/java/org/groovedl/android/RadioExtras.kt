package org.groovedl.android

import android.os.Bundle
import androidx.media3.common.MediaItem
import org.json.JSONObject

object RadioExtras {
    const val SEED="groovedl.radio.seed"
    fun seed(item:MediaItem?):RadioSeed? = try {
        item?.requestMetadata?.extras?.getString(SEED)?.let { RadioSeed.parse(JSONObject(it)) }
    } catch(_:Exception){null}
    fun attach(item:MediaItem,seed:RadioSeed?):MediaItem {
        if(seed==null)return item
        return item.buildUpon().setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(Bundle().apply { putString(SEED,seed.json().toString()) }).build()).build()
    }
}

package com.wireguard.android.util

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.wireguard.android.R
import com.wireguard.android.model.FlowEgressKind
import com.wireguard.android.model.formatFlowEndpoint

object FlowRowBinder {

    /**
     * Binds one flow row: destination with a status dot, a muted "protocol · transport · address"
     * line, and the live TX/RX rates. Packet and byte totals are left to the flow details screen.
     */
    fun bindFlowRow(
        parent: LinearLayout,
        data: FlowRowData,
        inflater: LayoutInflater,
        context: Context,
        onClick: ((FlowRowData) -> Unit)? = null,
    ): View {
        val row = inflater.inflate(R.layout.flow_row, parent, false) as LinearLayout

        val statusDot = row.findViewById<ImageView>(R.id.flow_row_status_dot)
        val dstView = row.findViewById<TextView>(R.id.flow_row_destination)
        val detailsView = row.findViewById<TextView>(R.id.flow_row_details)
        val txView = row.findViewById<TextView>(R.id.flow_row_tx)
        val rxView = row.findViewById<TextView>(R.id.flow_row_rx)
        val chevron = row.findViewById<ImageView>(R.id.flow_row_chevron)

        val flow = data.flow
        val isSCION = flow.egressKindEnum == FlowEgressKind.SCION

        statusDot.setColorFilter(ContextCompat.getColor(context, data.statusDotColorRes))

        val endpoint = flow.endpointA
        dstView.text = data.displayDestination ?: formatFlowEndpoint(endpoint.address, endpoint.port, flow.protocol)

        detailsView.text = listOfNotNull(
            data.protocolLabel,
            if (isSCION) context.getString(R.string.flow_scion_badge_label) else "IPv${flow.ipVersion}",
            data.displaySecondary,
        ).joinToString(" · ")

        txView.text = data.txRateText
        rxView.text = data.rxRateText

        // Only SCION flows have a details screen, so only they look and act tappable.
        chevron.visibility = if (isSCION) View.VISIBLE else View.INVISIBLE
        if (onClick != null && isSCION) {
            row.isClickable = true
            row.isFocusable = true
            row.setOnClickListener { onClick(data) }
        }

        row.contentDescription = context.getString(
            R.string.flow_row_content_description,
            data.protocolLabel,
            data.displayDestination.orEmpty(),
            data.statusLabel,
            data.txRateText,
            data.rxRateText,
        )
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES

        return row
    }
}

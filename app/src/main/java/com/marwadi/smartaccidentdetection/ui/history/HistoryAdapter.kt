package com.marwadi.smartaccidentdetection.ui.history

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.marwadi.smartaccidentdetection.data.model.AccidentRecord
import com.marwadi.smartaccidentdetection.databinding.ItemHistoryBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryAdapter(
    private var records: List<AccidentRecord>
) : RecyclerView.Adapter<HistoryAdapter.HistoryViewHolder>() {

    private val dateFormat = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())

    fun updateData(newRecords: List<AccidentRecord>) {
        this.records = newRecords
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HistoryViewHolder {
        val binding = ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return HistoryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: HistoryViewHolder, position: Int) {
        holder.bind(records[position])
    }

    override fun getItemCount(): Int = records.size

    inner class HistoryViewHolder(private val binding: ItemHistoryBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(record: AccidentRecord) {
            binding.tvHistoryTime.text = dateFormat.format(Date(record.timestamp))
            binding.tvHistoryGForce.text = "💥 Impact: ${String.format(Locale.US, "%.1f", record.impactGForce)}G"
            binding.tvHistoryAddress.text = "📍 ${record.address}"

            when (record.status) {
                "SOS Sent" -> {
                    binding.tvHistoryStatusBadge.text = "🚨 SOS TRANSMITTED"
                    binding.tvHistoryStatusBadge.setBackgroundColor(Color.parseColor("#33FF1744"))
                    binding.tvHistoryStatusBadge.setTextColor(Color.parseColor("#FF1744"))
                    binding.tvHistoryDetails.text = record.cancelReason ?: "SMS submitted: ${record.contactsAlertedCount} contacts • recipient delivery unconfirmed"
                }
                "Cancelled by User" -> {
                    binding.tvHistoryStatusBadge.text = "SAFE • CANCELLED"
                    binding.tvHistoryStatusBadge.setBackgroundColor(Color.parseColor("#3300E676"))
                    binding.tvHistoryStatusBadge.setTextColor(Color.parseColor("#00E676"))
                    binding.tvHistoryDetails.text = "Reason: ${record.cancelReason ?: "False Alarm"}"
                }
                "Simulation Test" -> {
                    binding.tvHistoryStatusBadge.text = "SIMULATION TEST"
                    binding.tvHistoryStatusBadge.setBackgroundColor(Color.parseColor("#33FFB300"))
                    binding.tvHistoryStatusBadge.setTextColor(Color.parseColor("#FFB300"))
                    binding.tvHistoryDetails.text = "Practice only. No texts or calls were made."
                }
                else -> {
                    binding.tvHistoryStatusBadge.text = "CHECK SOS STATUS"
                    binding.tvHistoryStatusBadge.setTextColor(Color.parseColor("#EAC88B"))
                    binding.tvHistoryDetails.text = record.cancelReason ?: "No confirmed SMS submission. Check your SIM and permissions."
                }
            }

            binding.tvHistoryMapLink.visibility = if (record.latitude == 0.0 && record.longitude == 0.0) View.GONE else View.VISIBLE

            binding.tvHistoryMapLink.setOnClickListener {
                val context = binding.root.context
                val uri = Uri.parse("https://maps.google.com/?q=${record.latitude},${record.longitude}")
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: android.content.ActivityNotFoundException) {
                    android.widget.Toast.makeText(context, "No maps app or browser is available", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

package com.marwadi.smartaccidentdetection.ui.contacts

import android.content.Intent
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.databinding.ItemContactBinding
import com.marwadi.smartaccidentdetection.ui.widget.Motion
import com.marwadi.smartaccidentdetection.ui.widget.springPress

class ContactsAdapter(
    private var contacts: List<EmergencyContact>,
    private val onDeleteClicked: (EmergencyContact) -> Unit
) : RecyclerView.Adapter<ContactsAdapter.ContactViewHolder>() {

    /** Rows already shown once; only first appearances get the entrance animation. */
    private val animatedIds = HashSet<Long>()

    fun updateData(newContacts: List<EmergencyContact>) {
        this.contacts = newContacts
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ContactViewHolder {
        val binding = ItemContactBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        binding.btnCallContact.springPress()
        binding.btnDeleteContact.springPress()
        return ContactViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ContactViewHolder, position: Int) {
        val contact = contacts[position]
        // A recycled row may still be mid-entrance; settle it before rebinding.
        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.translationY = 0f
        holder.bind(contact)
        if (animatedIds.add(contact.id)) holder.enter(position)
    }

    override fun getItemCount(): Int = contacts.size

    inner class ContactViewHolder(private val binding: ItemContactBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(contact: EmergencyContact) {
            binding.tvContactName.text = contact.name
            val phone = com.marwadi.smartaccidentdetection.data.model.PhoneNumbers.normalize(contact.phoneNumber)
            binding.tvContactPhone.text = phone ?: "Phone number not added"
            binding.btnCallContact.isEnabled = phone != null
            binding.btnDeleteContact.text = if (contact.id < 0) "Manage link" else binding.root.context.getString(R.string.contact_remove)
            binding.tvRelationBadge.text = contact.relation
            binding.tvContactAvatar.text = contact.name.take(1).uppercase()
            binding.btnCallContact.contentDescription =
                binding.root.context.getString(R.string.medical_call_a11y, contact.name)

            binding.btnCallContact.setOnClickListener {
                val callIntent = Intent(Intent.ACTION_DIAL).apply {
                    data = Uri.parse("tel:${contact.phoneNumber}")
                }
                binding.root.context.startActivity(callIntent)
            }

            binding.btnDeleteContact.setOnClickListener {
                onDeleteClicked(contact)
            }
        }

        /** Rows rise in one after another, capped so a long list does not lag. */
        fun enter(position: Int) {
            if (!Motion.animationsEnabled()) return
            val view = binding.root
            val rise = 24f * view.resources.displayMetrics.density
            view.alpha = 0f
            view.translationY = rise
            view.animate()
                .alpha(1f).translationY(0f)
                .setStartDelay(position.coerceAtMost(8) * Motion.STAGGER_MS)
                .setDuration(Motion.ENTER_MS)
                .setInterpolator(Motion.standard)
                .start()
        }
    }
}

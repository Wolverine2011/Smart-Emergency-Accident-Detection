package com.marwadi.smartaccidentdetection.ui.contacts

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marwadi.smartaccidentdetection.R
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.data.model.EmergencyContact
import com.marwadi.smartaccidentdetection.data.model.PhoneNumbers
import com.marwadi.smartaccidentdetection.databinding.DialogAddContactBinding
import com.marwadi.smartaccidentdetection.databinding.FragmentContactsBinding
import com.marwadi.smartaccidentdetection.ui.widget.springPress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import com.marwadi.smartaccidentdetection.family.FamilyRepository
import kotlinx.coroutines.launch

class ContactsFragment : Fragment() {

    private var _binding: FragmentContactsBinding? = null
    private val binding get() = _binding!!
    private lateinit var db: AppDatabase
    private lateinit var adapter: ContactsAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentContactsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = AppDatabase.getDatabase(requireContext())

        setupRecyclerView()
        setupListeners()
        observeContacts()
    }

    private fun setupRecyclerView() {
        adapter = ContactsAdapter(emptyList()) { contact ->
            confirmDeleteContact(contact)
        }
        binding.rvContacts.layoutManager = LinearLayoutManager(requireContext())
        binding.rvContacts.adapter = adapter
    }

    private fun setupListeners() {
        binding.fabAddContact.setOnClickListener {
            showAddContactDialog()
        }

        binding.btnSendTestSms.setOnClickListener {
            startActivity(android.content.Intent(requireContext(), com.marwadi.smartaccidentdetection.ui.simulator.CrashSimulatorActivity::class.java))
        }
        binding.fabAddContact.springPress()
        binding.btnSendTestSms.springPress()
    }

    private fun observeContacts() {
        // Scoped to the view so a recreated view does not stack a second collector.
        viewLifecycleOwner.lifecycleScope.launch {
            combine(db.contactDao().getAllContacts(), FamilyRepository.links) { local, _ ->
                (FamilyRepository.protectedContacts() + local).distinctBy { PhoneNumbers.normalize(it.phoneNumber) ?: "contact:${it.id}" }
            }.collectLatest { contacts ->
                if (_binding == null) return@collectLatest
                binding.tvContactsCountSubtitle.text = getString(R.string.contacts_count, contacts.size)
                if (contacts.isEmpty()) {
                    binding.layoutEmptyContacts.visibility = View.VISIBLE
                    binding.rvContacts.visibility = View.GONE
                } else {
                    binding.layoutEmptyContacts.visibility = View.GONE
                    binding.rvContacts.visibility = View.VISIBLE
                    adapter.updateData(contacts)
                }
            }
        }
    }

    private fun showAddContactDialog() {
        val dialogBinding = DialogAddContactBinding.inflate(layoutInflater)
        // Pre-fill +91 default country code
        dialogBinding.etContactPhone.setText("+91 ")
        dialogBinding.etContactPhone.setSelection(dialogBinding.etContactPhone.text?.length ?: 0)

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setView(dialogBinding.root)
            .setPositiveButton("Save Guardian", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = dialogBinding.etContactName.text?.toString()?.trim().orEmpty()
                val phone = PhoneNumbers.normalize(dialogBinding.etContactPhone.text?.toString().orEmpty())
                val relation = dialogBinding.etContactRelation.text?.toString()?.trim().orEmpty()

                if (name.isBlank() || phone == null) {
                    if (name.isBlank()) dialogBinding.etContactName.error = "Enter a name"
                    if (phone == null) dialogBinding.etContactPhone.error = "Enter a valid mobile number, for example +91 98765 43210"
                    return@setOnClickListener
                }

                val finalPhone = phone
                lifecycleScope.launch(Dispatchers.IO) {
                    val newContact = EmergencyContact(
                        name = name,
                        phoneNumber = finalPhone,
                        relation = if (relation.isBlank()) "Family" else relation
                    )
                    db.contactDao().insertContact(newContact)
                }
                Toast.makeText(requireContext(), "Emergency guardian added!", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun confirmDeleteContact(contact: EmergencyContact) {
        if (contact.id < 0 || FamilyRepository.protectedContacts().any {
                PhoneNumbers.normalize(it.phoneNumber) == PhoneNumbers.normalize(contact.phoneNumber) }) {
            MaterialAlertDialogBuilder(requireContext()).setTitle("Family approval required")
                .setMessage("This linked family contact stays available for SOS until they approve removal. Open Family to send the request.")
                .setPositiveButton("Open Family") { _, _ -> startActivity(android.content.Intent(requireContext(), com.marwadi.smartaccidentdetection.ui.family.FamilyActivity::class.java)) }
                .setNegativeButton("Keep contact", null).show()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle("Remove Contact?")
            .setMessage("Are you sure you want to remove ${contact.name} from emergency guardians?")
            .setPositiveButton("Remove") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    db.contactDao().deleteContact(contact)
                }
                Toast.makeText(requireContext(), "Contact removed", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

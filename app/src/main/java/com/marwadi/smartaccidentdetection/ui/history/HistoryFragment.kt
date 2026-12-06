package com.marwadi.smartaccidentdetection.ui.history

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marwadi.smartaccidentdetection.data.db.AppDatabase
import com.marwadi.smartaccidentdetection.databinding.FragmentHistoryBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!
    private lateinit var db: AppDatabase
    private lateinit var adapter: HistoryAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        db = AppDatabase.getDatabase(requireContext())

        setupRecyclerView()
        setupListeners()
        observeHistory()
    }

    private fun setupRecyclerView() {
        adapter = HistoryAdapter(emptyList())
        binding.rvHistory.layoutManager = LinearLayoutManager(requireContext())
        binding.rvHistory.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnClearHistory.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Clear Incident History?")
                .setMessage("Are you sure you want to delete all recorded incident logs?")
                .setPositiveButton("Clear All") { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        db.accidentDao().clearHistory()
                    }
                    Toast.makeText(requireContext(), "Incident history cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun observeHistory() {
        viewLifecycleOwner.lifecycleScope.launch {
            db.accidentDao().getAllRecords().collectLatest { records ->
                if (records.isEmpty()) {
                    binding.layoutEmptyHistory.visibility = View.VISIBLE
                    binding.rvHistory.visibility = View.GONE
                    binding.tvHistorySubtitle.text = "No incidents logged yet"
                } else {
                    binding.layoutEmptyHistory.visibility = View.GONE
                    binding.rvHistory.visibility = View.VISIBLE
                    binding.tvHistorySubtitle.text = "${records.size} total incident log(s)"
                    adapter.updateData(records)
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

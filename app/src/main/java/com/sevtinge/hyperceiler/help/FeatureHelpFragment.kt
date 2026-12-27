package com.sevtinge.hyperceiler.help

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sevtinge.hyperceiler.R
import fan.appcompat.app.AppCompatActivity

/**
 * 全站「功能帮助与说明」页面：
 * - 顶部实时搜索栏（支持标题/说明/别名/模块匹配）；
 * - 横向模块筛选胶囊（支持传入 EXTRA_MODULE_FILTER 自动定位当前模块）；
 * - 与长按 0.5 秒弹窗共享 FeatureHelpCatalog 单源文案。
 */
class FeatureHelpFragment : Fragment() {

    private var rootView: View? = null
    private var searchInput: EditText? = null
    private var searchClear: TextView? = null
    private var chipsScroll: HorizontalScrollView? = null
    private var chipsContainer: LinearLayout? = null
    private var resultMeta: TextView? = null
    private var recyclerView: RecyclerView? = null
    private var emptyView: TextView? = null

    private val chipViews = LinkedHashMap<String, TextView>()
    private lateinit var adapter: HelpListAdapter

    private var currentModule: String = "全部"
    private var currentQuery: String = ""

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_feature_help, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle("功能帮助与说明")
            setDisplayHomeAsUpEnabled(true)
        }

        val initialMod = arguments?.getString(EXTRA_MODULE_FILTER)
        if (!initialMod.isNullOrBlank() && FeatureHelpCatalog.MODULES.contains(initialMod)) {
            currentModule = initialMod
        }

        setupBackMenu()
        bindViews(view)
        applySafeInsets(view)
        buildModuleChips()
        setupSearch()
        applyFilter()
        scrollSelectedChipIntoView()
    }

    private fun setupBackMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {}
                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    if (menuItem.itemId == android.R.id.home) {
                        activity?.onBackPressedDispatcher?.onBackPressed()
                        return true
                    }
                    return false
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )
    }

    private fun bindViews(view: View) {
        rootView = view.findViewById(R.id.help_root)
        searchInput = view.findViewById(R.id.help_search_input)
        searchClear = view.findViewById(R.id.help_search_clear)
        chipsScroll = view.findViewById(R.id.help_chips_scroll)
        chipsContainer = view.findViewById(R.id.help_chips_container)
        resultMeta = view.findViewById(R.id.help_result_meta)
        recyclerView = view.findViewById(R.id.help_recycler)
        emptyView = view.findViewById(R.id.help_empty_view)

        adapter = HelpListAdapter()
        recyclerView?.apply {
            layoutManager = LinearLayoutManager(requireContext())
            itemAnimator = null
            setHasFixedSize(false)
            adapter = this@FeatureHelpFragment.adapter
        }
    }

    private fun applySafeInsets(view: View) {
        val root = rootView ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            val top = contentInset?.top ?: 0
            val bottom = maxOf(sysBars.bottom, contentInset?.bottom ?: 0)
            v.setPadding(sysBars.left, top, sysBars.right, bottom)
            insets
        }
        view.post {
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            if (contentInset != null && contentInset.top > root.paddingTop) {
                root.setPadding(
                    maxOf(root.paddingLeft, contentInset.left),
                    maxOf(root.paddingTop, contentInset.top),
                    maxOf(root.paddingRight, contentInset.right),
                    maxOf(root.paddingBottom, contentInset.bottom)
                )
            }
            ViewCompat.requestApplyInsets(root)
        }
    }

    private fun buildModuleChips() {
        val container = chipsContainer ?: return
        val ctx = requireContext()
        container.removeAllViews()
        chipViews.clear()

        val dp12 = dp(12)
        val dp6 = dp(6)
        val dp8 = dp(8)

        for (mod in FeatureHelpCatalog.MODULES) {
            val tv = TextView(ctx).apply {
                text = mod
                textSize = 12.5f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp12, dp6, dp12, dp6)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp8
                }
                setOnClickListener {
                    if (currentModule != mod) {
                        currentModule = mod
                        updateChipStyles()
                        applyFilter()
                    }
                }
            }
            chipViews[mod] = tv
            container.addView(tv)
        }
        updateChipStyles()
    }

    private fun updateChipStyles() {
        val ctx = context ?: return
        val normalColor = ctx.getColor(R.color.color_on_surface_tertiary)
        for ((mod, tv) in chipViews) {
            val selected = mod == currentModule
            if (selected) {
                tv.setBackgroundResource(R.drawable.bg_ht_chip_selected)
                tv.setTextColor(Color.WHITE)
            } else {
                tv.setBackgroundResource(R.drawable.bg_ht_chip_unselected)
                tv.setTextColor(normalColor)
            }
        }
    }

    private fun scrollSelectedChipIntoView() {
        val target = chipViews[currentModule] ?: return
        chipsScroll?.post {
            val x = (target.left - dp(16)).coerceAtLeast(0)
            chipsScroll?.smoothScrollTo(x, 0)
        }
    }

    private fun setupSearch() {
        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString().orEmpty()
                searchClear?.visibility = if (currentQuery.isEmpty()) View.GONE else View.VISIBLE
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        searchClear?.setOnClickListener {
            searchInput?.setText("")
        }
    }

    private fun applyFilter() {
        val list = FeatureHelpCatalog.search(currentQuery, currentModule)
        adapter.submit(list)
        emptyView?.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        recyclerView?.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        resultMeta?.text = if (currentModule == "全部" && currentQuery.isBlank()) {
            "共收录 ${list.size} 项功能说明 · 在任意页面长按开关 0.5 秒也可快速查看"
        } else {
            "当前显示 ${list.size} 项说明"
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private class HelpListAdapter : RecyclerView.Adapter<HelpViewHolder>() {
        private var data: List<FeatureHelpCatalog.HelpItem> = emptyList()

        fun submit(items: List<FeatureHelpCatalog.HelpItem>) {
            data = items
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HelpViewHolder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_feature_help, parent, false)
            return HelpViewHolder(v)
        }

        override fun onBindViewHolder(holder: HelpViewHolder, position: Int) {
            holder.bind(data[position])
        }

        override fun getItemCount(): Int = data.size
    }

    private class HelpViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val titleTv: TextView = itemView.findViewById(R.id.help_item_title)
        private val moduleTv: TextView = itemView.findViewById(R.id.help_item_module)
        private val descTv: TextView = itemView.findViewById(R.id.help_item_desc)
        private val effectTv: TextView = itemView.findViewById(R.id.help_item_effect)
        private val riskBox: View = itemView.findViewById(R.id.help_item_risk_box)
        private val riskTv: TextView = itemView.findViewById(R.id.help_item_risk_text)

        fun bind(item: FeatureHelpCatalog.HelpItem) {
            titleTv.text = item.title
            moduleTv.text = item.module
            descTv.text = item.description
            if (item.effectHint.isNotBlank()) {
                effectTv.visibility = View.VISIBLE
                effectTv.text = "生效：${item.effectHint}"
            } else {
                effectTv.visibility = View.GONE
            }
            riskBox.visibility = View.GONE
        }
    }

    companion object {
        const val EXTRA_MODULE_FILTER = "extra_help_module_filter"
    }
}

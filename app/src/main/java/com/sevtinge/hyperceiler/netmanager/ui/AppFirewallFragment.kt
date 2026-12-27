package com.sevtinge.hyperceiler.netmanager.ui

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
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
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.sevtinge.hyperceiler.R
import com.sevtinge.hyperceiler.netmanager.core.AppFirewallManager
import com.sevtinge.hyperceiler.netmanager.core.NetRootShell
import com.sevtinge.hyperceiler.netmanager.data.AppFirewallStore
import fan.appcompat.app.AlertDialog
import fan.appcompat.app.AppCompatActivity
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 应用联网控制页（轻量 UID 防火墙）：
 * - 顶部搜索 +「全部 / 已限制」筛选胶囊；
 * - 每行「应用图标 + 应用名 + 右侧 Wi-Fi / 移动数据 双图标开关」；
 * - 乐观切换 + 失败回滚，保护系统/HyperTool/代理核心白名单。
 */
class AppFirewallFragment : Fragment() {

    private data class AppEntry(
        val packageName: String,
        val label: String,
        val uid: Int,
        val isSystem: Boolean,
        val isProtected: Boolean,
        val icon: Drawable?,
        var blockWifi: Boolean,
        var blockMobile: Boolean
    ) {
        val isRestricted: Boolean
            get() = blockWifi || blockMobile
    }

    private var rootView: View? = null
    private var searchInput: EditText? = null
    private var filterAllBtn: TextView? = null
    private var filterRestrictedBtn: TextView? = null
    private var recyclerView: RecyclerView? = null
    private var emptyTv: TextView? = null

    private val allApps = mutableListOf<AppEntry>()
    private val visibleApps = mutableListOf<AppEntry>()
    private var adapter: AppListAdapter? = null

    private var queryText: String = ""
    private var onlyRestricted: Boolean = false
    private var showSystemApps: Boolean = false
    private var isLoadingApps: Boolean = false

    private val loaderExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HyperTool-AppList").apply { isDaemon = true }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        return inflater.inflate(R.layout.fragment_app_firewall, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? AppCompatActivity)?.appCompatActionBar?.apply {
            setTitle(R.string.net_mgr_entry_app_fw_title)
            setDisplayHomeAsUpEnabled(true)
        }
        setupMenu()
        bindViews(view)
        applySafeInsets(view)
        bindActions()
        loadAppsAsync()
    }

    override fun onDestroy() {
        super.onDestroy()
        loaderExecutor.shutdownNow()
    }

    private fun setupMenu() {
        requireActivity().addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menu.add(
                        Menu.NONE,
                        MENU_TOGGLE_SYSTEM,
                        Menu.NONE,
                        if (showSystemApps) "隐藏系统应用" else getString(R.string.net_mgr_app_fw_show_system)
                    ).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                    menu.add(Menu.NONE, MENU_ALLOW_ALL, Menu.NONE, R.string.net_mgr_app_fw_allow_all)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
                }

                override fun onPrepareMenu(menu: Menu) {
                    menu.findItem(MENU_TOGGLE_SYSTEM)?.title =
                        if (showSystemApps) "隐藏系统应用" else getString(R.string.net_mgr_app_fw_show_system)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        android.R.id.home -> {
                            activity?.onBackPressedDispatcher?.onBackPressed()
                            true
                        }
                        MENU_TOGGLE_SYSTEM -> {
                            showSystemApps = !showSystemApps
                            requireActivity().invalidateMenu()
                            applyFilterAndRender()
                            true
                        }
                        MENU_ALLOW_ALL -> {
                            confirmAllowAll()
                            true
                        }
                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )
    }

    private fun applySafeInsets(root: View) {
        val target = rootView ?: return
        ViewCompat.setOnApplyWindowInsetsListener(target) { v, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            val top = maxOf(sysBars.top, contentInset?.top ?: 0)
            val bottom = maxOf(sysBars.bottom, contentInset?.bottom ?: 0)
            v.setPadding(sysBars.left, top, sysBars.right, bottom)
            insets
        }
        root.post {
            val contentInset = (activity as? AppCompatActivity)?.contentInset
            if (contentInset != null && (contentInset.top > target.paddingTop || contentInset.bottom > target.paddingBottom)) {
                target.setPadding(
                    maxOf(target.paddingLeft, contentInset.left),
                    maxOf(target.paddingTop, contentInset.top),
                    maxOf(target.paddingRight, contentInset.right),
                    maxOf(target.paddingBottom, contentInset.bottom)
                )
            }
            ViewCompat.requestApplyInsets(target)
        }
    }

    private fun bindViews(view: View) {
        rootView = view.findViewById(R.id.net_app_fw_root)
        searchInput = view.findViewById(R.id.net_app_fw_search)
        filterAllBtn = view.findViewById(R.id.net_app_fw_filter_all)
        filterRestrictedBtn = view.findViewById(R.id.net_app_fw_filter_restricted)
        recyclerView = view.findViewById(R.id.net_app_fw_recycler)
        emptyTv = view.findViewById(R.id.net_app_fw_empty)

        adapter = AppListAdapter(
            items = visibleApps,
            onToggleWifi = { entry, pos -> toggleRule(entry, pos, toggleWifi = true) },
            onToggleMobile = { entry, pos -> toggleRule(entry, pos, toggleWifi = false) }
        )
        recyclerView?.layoutManager = LinearLayoutManager(requireContext())
        recyclerView?.adapter = adapter
    }

    private fun bindActions() {
        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                queryText = s?.toString().orEmpty().trim()
                applyFilterAndRender()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        filterAllBtn?.setOnClickListener {
            if (onlyRestricted) {
                onlyRestricted = false
                updateFilterCapsules()
                applyFilterAndRender()
            }
        }

        filterRestrictedBtn?.setOnClickListener {
            if (!onlyRestricted) {
                onlyRestricted = true
                updateFilterCapsules()
                applyFilterAndRender()
            }
        }
    }

    private fun loadAppsAsync() {
        val ctx = context?.applicationContext ?: return
        isLoadingApps = true
        emptyTv?.visibility = View.VISIBLE
        emptyTv?.text = "正在加载应用列表…"

        loaderExecutor.execute {
            val pm = ctx.packageManager
            val savedRules = AppFirewallStore.getAllRules(ctx)
            val installed = try {
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            } catch (_: Throwable) {
                emptyList()
            }
            val collator = Collator.getInstance(Locale.CHINA)
            val list = mutableListOf<AppEntry>()
            for (info in installed) {
                val pkg = info.packageName ?: continue
                if (pkg == ctx.packageName) continue
                val uid = info.uid
                if (uid <= 0) continue
                val isSys = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                val isProtected = AppFirewallManager.isProtectedTarget(uid, pkg)
                val label = try {
                    pm.getApplicationLabel(info).toString().trim().ifBlank { pkg }
                } catch (_: Throwable) {
                    pkg
                }
                val icon = try {
                    pm.getApplicationIcon(info)
                } catch (_: Throwable) {
                    null
                }
                val rule = savedRules[pkg]
                list.add(
                    AppEntry(
                        packageName = pkg,
                        label = label,
                        uid = uid,
                        isSystem = isSys,
                        isProtected = isProtected,
                        icon = icon,
                        blockWifi = if (isProtected) false else (rule?.blockWifi ?: false),
                        blockMobile = if (isProtected) false else (rule?.blockMobile ?: false)
                    )
                )
            }
            list.sortWith { a, b ->
                val ra = if (a.isRestricted) 0 else 1
                val rb = if (b.isRestricted) 0 else 1
                if (ra != rb) ra.compareTo(rb) else collator.compare(a.label, b.label)
            }

            NetRootShell.postToMain {
                if (!isAliveUi()) return@postToMain
                isLoadingApps = false
                allApps.clear()
                allApps.addAll(list)
                updateFilterCapsules()
                applyFilterAndRender()
            }
        }
    }

    private fun toggleRule(entry: AppEntry, position: Int, toggleWifi: Boolean) {
        val ctx = context ?: return
        if (entry.isProtected) {
            showToast("系统或代理核心受保护，不可断网")
            return
        }
        val prevWifi = entry.blockWifi
        val prevMobile = entry.blockMobile
        val nextWifi = if (toggleWifi) !prevWifi else prevWifi
        val nextMobile = if (!toggleWifi) !prevMobile else prevMobile

        // 乐观更新 UI
        entry.blockWifi = nextWifi
        entry.blockMobile = nextMobile
        adapter?.notifyItemChanged(position)
        updateFilterCapsules()

        AppFirewallManager.applyAppRuleAsync(
            context = ctx,
            packageName = entry.packageName,
            uid = entry.uid,
            blockWifi = nextWifi,
            blockMobile = nextMobile
        ) { res ->
            if (!isAliveUi()) return@applyAppRuleAsync
            if (!res.ok) {
                entry.blockWifi = prevWifi
                entry.blockMobile = prevMobile
                adapter?.notifyItemChanged(position)
                updateFilterCapsules()
                showToast(res.message)
            } else if (onlyRestricted && !entry.isRestricted) {
                applyFilterAndRender()
            }
        }
    }

    private fun confirmAllowAll() {
        val ctx = context ?: return
        val restrictedCount = allApps.count { it.isRestricted }
        if (restrictedCount == 0) {
            showToast("当前没有受限应用")
            return
        }
        AlertDialog.Builder(ctx)
            .setTitle("全部放行")
            .setMessage("恢复全部 $restrictedCount 个受限应用的 Wi-Fi 与移动数据联网权限？")
            .setPositiveButton("确认放行") { _, _ ->
                AppFirewallManager.clearAllAsync(ctx) { res ->
                    if (!isAliveUi()) return@clearAllAsync
                    allApps.forEach {
                        it.blockWifi = false
                        it.blockMobile = false
                    }
                    updateFilterCapsules()
                    applyFilterAndRender()
                    showToast(res.message)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateFilterCapsules() {
        val ctx = context ?: return
        val restrictedCount = allApps.count { it.isRestricted }
        filterRestrictedBtn?.text = if (restrictedCount > 0) {
            "${getString(R.string.net_mgr_app_fw_filter_restricted)} ($restrictedCount)"
        } else {
            getString(R.string.net_mgr_app_fw_filter_restricted)
        }

        if (!onlyRestricted) {
            filterAllBtn?.setBackgroundResource(R.drawable.bg_step_btn_primary)
            filterAllBtn?.setTextColor(Color.WHITE)
            filterRestrictedBtn?.setBackgroundResource(R.drawable.bg_step_capsule)
            filterRestrictedBtn?.setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
        } else {
            filterAllBtn?.setBackgroundResource(R.drawable.bg_step_capsule)
            filterAllBtn?.setTextColor(ctx.getColor(R.color.color_on_surface_tertiary))
            filterRestrictedBtn?.setBackgroundResource(R.drawable.bg_step_btn_primary)
            filterRestrictedBtn?.setTextColor(Color.WHITE)
        }
    }

    private fun applyFilterAndRender() {
        if (isLoadingApps) return
        val q = queryText.lowercase(Locale.ROOT)
        visibleApps.clear()
        for (app in allApps) {
            if (!showSystemApps && app.isSystem && !app.isRestricted) continue
            if (onlyRestricted && !app.isRestricted) continue
            if (q.isNotEmpty()) {
                val hitLabel = app.label.lowercase(Locale.ROOT).contains(q)
                val hitPkg = app.packageName.lowercase(Locale.ROOT).contains(q)
                if (!hitLabel && !hitPkg) continue
            }
            visibleApps.add(app)
        }
        adapter?.notifyDataSetChanged()
        if (visibleApps.isEmpty()) {
            emptyTv?.visibility = View.VISIBLE
            emptyTv?.text = if (onlyRestricted && queryText.isEmpty()) {
                "暂无受限应用"
            } else {
                getString(R.string.net_mgr_app_fw_empty)
            }
        } else {
            emptyTv?.visibility = View.GONE
        }
    }

    private fun isAliveUi(): Boolean = isAdded && view != null && activity?.isFinishing != true

    private fun showToast(msg: String) {
        context?.let { Toast.makeText(it, msg, Toast.LENGTH_SHORT).show() }
    }

    private class AppListAdapter(
        private val items: List<AppEntry>,
        private val onToggleWifi: (AppEntry, Int) -> Unit,
        private val onToggleMobile: (AppEntry, Int) -> Unit
    ) : RecyclerView.Adapter<AppListAdapter.Holder>() {

        class Holder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val icon: ImageView = itemView.findViewById(R.id.item_app_fw_icon)
            val name: TextView = itemView.findViewById(R.id.item_app_fw_name)
            val tag: TextView = itemView.findViewById(R.id.item_app_fw_tag)
            val btnWifi: ImageButton = itemView.findViewById(R.id.item_app_fw_wifi)
            val btnMobile: ImageButton = itemView.findViewById(R.id.item_app_fw_mobile)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_app_firewall, parent, false)
            return Holder(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            holder.name.text = entry.label
            if (entry.icon != null) {
                holder.icon.setImageDrawable(entry.icon)
            } else {
                holder.icon.setImageResource(android.R.drawable.sym_def_app_icon)
            }

            if (entry.isProtected) {
                holder.tag.visibility = View.VISIBLE
                holder.tag.text = "受保护"
                holder.tag.setTextColor(holder.itemView.context.getColor(R.color.color_on_surface_tertiary))
            } else if (entry.blockWifi && entry.blockMobile) {
                holder.tag.visibility = View.VISIBLE
                holder.tag.text = "已完全断网"
                holder.tag.setTextColor(Color.parseColor("#FFE05A47"))
            } else if (entry.blockWifi) {
                holder.tag.visibility = View.VISIBLE
                holder.tag.text = "已禁 Wi-Fi"
                holder.tag.setTextColor(Color.parseColor("#FFE05A47"))
            } else if (entry.blockMobile) {
                holder.tag.visibility = View.VISIBLE
                holder.tag.text = "已禁移动数据"
                holder.tag.setTextColor(Color.parseColor("#FFE05A47"))
            } else {
                holder.tag.visibility = View.GONE
            }

            holder.btnWifi.setImageResource(
                if (entry.blockWifi) R.drawable.ic_net_wifi_off else R.drawable.ic_net_wifi_on
            )
            holder.btnMobile.setImageResource(
                if (entry.blockMobile) R.drawable.ic_net_mobile_off else R.drawable.ic_net_mobile_on
            )
            val alpha = if (entry.isProtected) 0.35f else 1.0f
            holder.btnWifi.alpha = alpha
            holder.btnMobile.alpha = alpha

            holder.btnWifi.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onToggleWifi(items[pos], pos)
            }
            holder.btnMobile.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) onToggleMobile(items[pos], pos)
            }
        }
    }

    companion object {
        private const val MENU_TOGGLE_SYSTEM = 2101
        private const val MENU_ALLOW_ALL = 2102
    }
}

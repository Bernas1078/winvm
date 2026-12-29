            setTextColor(mainText)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            content.addView(this)
        }

    private fun choiceField(label: String, options: List<String>, selected: String): Spinner {
        content.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(secondaryText)
            setPadding(dp(2), dp(8), 0, dp(3))
        })
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(options.indexOf(selected).coerceAtLeast(0))
            content.addView(this, matchParams())
        }
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 13f
            setTextColor(mainText)
            setOnClickListener { action() }
            content.addView(this, matchParams().apply { topMargin = dp(5); bottomMargin = dp(3) })
        }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun weightParams() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun matchParams() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun sh(value: String) = "'" + value.replace("'", "'\\''") + "'"
    private fun safeRegex(value: String) = value.replace(Regex("[^A-Za-z0-9_./-]"), "")
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onPause() {
        super.onPause()
        if (::nameField.isInitialized) {
            saveCurrentFields()
            saveVms()
        }
    }

    override fun onDestroy() {
        monitorRunnable?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }
}

package it.x8k.voya.assistant

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.TextView
import it.x8k.voya.R

class MistralModelAdapter(
    context: Context,
    models: List<MistralModelOption>,
) : ArrayAdapter<MistralModelOption>(context, android.R.layout.simple_spinner_item, models) {
    init {
        setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
        bind(super.getView(position, convertView, parent), position)

    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View =
        bind(super.getDropDownView(position, convertView, parent), position)

    private fun bind(view: View, position: Int): View {
        val option = getItem(position) ?: return view
        val label = if (option.label == option.id) {
            context.getString(R.string.config_model_price_unavailable, option.id)
        } else {
            "${option.label}\n${option.id}"
        }
        view.findViewById<TextView>(android.R.id.text1).text = label
        return view
    }
}

package com.nexa.app;

import android.app.Activity;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.*;
import android.graphics.drawable.GradientDrawable;

public class MainActivity extends Activity {

    int fondo = Color.rgb(13, 21, 34);
    int azul = Color.rgb(35, 119, 255);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(fondo);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(22, 35, 22, 25);

        scroll.addView(layout);

        TextView logo = new TextView(this);
        logo.setText("NE" + "XA");
        logo.setTextSize(38);
        logo.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        logo.setTextColor(Color.WHITE);
        logo.setGravity(Gravity.CENTER);
        layout.addView(logo);

        TextView subtitulo = new TextView(this);
        subtitulo.setText("VIDEO DOWNLOADER");
        subtitulo.setTextColor(azul);
        subtitulo.setTextSize(12);
        subtitulo.setGravity(Gravity.CENTER);
        layout.addView(subtitulo);

        espacio(layout, 30);

        TextView titulo = new TextView(this);
        titulo.setText("Descarga tus videos");
        titulo.setTextColor(Color.WHITE);
        titulo.setTextSize(23);
        titulo.setTypeface(null, Typeface.BOLD);
        layout.addView(titulo);

        TextView descripcion = new TextView(this);
        descripcion.setText("Descarga videos de tus plataformas favoritas.");
        descripcion.setTextColor(Color.LTGRAY);
        descripcion.setTextSize(14);
        layout.addView(descripcion);

        espacio(layout, 25);

        plataforma(layout, "TikTok");
        plataforma(layout, "Instagram");
        plataforma(layout, "Facebook");

        espacio(layout, 30);

        TextView descargas = new TextView(this);
        descargas.setText("Mis descargas");
        descargas.setTextColor(Color.WHITE);
        descargas.setTextSize(21);
        descargas.setTypeface(null, Typeface.BOLD);
        layout.addView(descargas);

        TextView mensaje = new TextView(this);
        mensaje.setText("Tus videos descargados aparecerán aquí.");
        mensaje.setTextColor(Color.LTGRAY);
        mensaje.setTextSize(14);
        mensaje.setPadding(0, 15, 0, 15);
        layout.addView(mensaje);

        setContentView(scroll);
    }

    void plataforma(LinearLayout layout, String nombre) {
        TextView etiqueta = new TextView(this);
        etiqueta.setText(nombre);
        etiqueta.setTextColor(Color.WHITE);
        etiqueta.setTextSize(17);
        etiqueta.setTypeface(null, Typeface.BOLD);
        etiqueta.setPadding(0, 12, 0, 8);
        layout.addView(etiqueta);

        EditText enlace = new EditText(this);
        enlace.setHint("Pega aquí el enlace de " + nombre);
        enlace.setHintTextColor(Color.GRAY);
        enlace.setTextColor(Color.WHITE);
        enlace.setSingleLine(true);
        enlace.setPadding(14, 12, 14, 12);
        enlace.setBackgroundColor(Color.rgb(29, 42, 59));
        layout.addView(enlace);

        Button boton = new Button(this);
        boton.setText("Descargar video");
        boton.setTextColor(Color.WHITE);
        boton.setBackgroundTintList(
            android.content.res.ColorStateList.valueOf(azul)
        );
        layout.addView(boton);

        ProgressBar progreso = new ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        );
        progreso.setMax(100);
        progreso.setProgress(0);
        layout.addView(progreso);
    }

    void espacio(LinearLayout layout, int alto) {
        Space espacio = new Space(this);
        layout.addView(espacio,
            new LinearLayout.LayoutParams(1, alto));
    }
}

// SPDX-License-Identifier: GPL-2.0-or-later
#include <gtk/gtk.h>
#include <stdio.h>

static unsigned windows, sequence;

static void closed(GtkWidget *widget, gpointer data)
{
    (void)widget;
    (void)data;
    if (!--windows) gtk_main_quit();
}

static gboolean resized(GtkWidget *widget, GdkEventConfigure *event, gpointer data)
{
    (void)data;
    printf("%s %dx%d\n", gtk_window_get_title(GTK_WINDOW(widget)), event->width, event->height);
    return FALSE;
}

static void selected(GtkMenuItem *item, gpointer window)
{
    (void)item;
    gtk_window_set_title(GTK_WINDOW(window), "Menu selected");
}

static void document(GtkButton *button, gpointer data)
{
    (void)button;
    (void)data;
    GtkWidget *window = gtk_window_new(GTK_WINDOW_TOPLEVEL);
    char title[48];
    snprintf(title, sizeof(title), "Walden document %u", ++sequence);
    ++windows;
    gtk_window_set_title(GTK_WINDOW(window), title);
    gtk_window_set_decorated(GTK_WINDOW(window), FALSE);
    GtkWidget *box = gtk_box_new(GTK_ORIENTATION_VERTICAL, 0);
    GtkWidget *open = gtk_button_new_with_label("Open document");
    GtkWidget *dropdown = gtk_menu_button_new();
    gtk_button_set_label(GTK_BUTTON(dropdown), "Open menu");
    GtkWidget *menu = gtk_menu_new();
    GtkWidget *item = gtk_menu_item_new_with_label("Select item");
    gtk_menu_shell_append(GTK_MENU_SHELL(menu), item);
    gtk_widget_show_all(menu);
    gtk_menu_button_set_popup(GTK_MENU_BUTTON(dropdown), menu);
    gtk_box_pack_start(GTK_BOX(box), open, TRUE, TRUE, 0);
    gtk_box_pack_start(GTK_BOX(box), dropdown, TRUE, TRUE, 0);
    gtk_container_add(GTK_CONTAINER(window), box);
    g_signal_connect(open, "clicked", G_CALLBACK(document), NULL);
    g_signal_connect(item, "activate", G_CALLBACK(selected), window);
    g_signal_connect(window, "configure-event", G_CALLBACK(resized), NULL);
    g_signal_connect(window, "destroy", G_CALLBACK(closed), NULL);
    gtk_widget_show_all(window);
}

int main(int argc, char **argv)
{
    setlinebuf(stdout);
    gtk_init(&argc, &argv);
    document(NULL, NULL);
    gtk_main();
    return 0;
}

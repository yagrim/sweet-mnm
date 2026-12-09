package org.mnm.gui;

import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.event.ItemEvent;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Shows a label and a drop-down list, and sends the selected value to a listener.
 * Note: while the drop-down list is open, the arrow keys only move the selection. The listener gets the value when
 * the user closes the list with Enter or with a mouse click. Escape, or a click outside the list, cancels the change.
 */
class ComboBoxOption<T> extends JPanel {

    private final JLabel label;
    private final JComboBox<T> comboBox = new JComboBox<>();
    private final Consumer<T> onChange;
    private T committedItem;
    private boolean popupOpen = false;

    ComboBoxOption(String text, List<T> items, T selectedItem, Consumer<T> onChange) {
        super(new FlowLayout(FlowLayout.LEFT, 5, 0));
        this.setAlignmentX(Component.LEFT_ALIGNMENT);
        this.onChange = onChange;

        label = new JLabel(text);
        items.forEach(comboBox::addItem);
        comboBox.setSelectedItem(selectedItem);
        committedItem = getSelectedItem();
        // Add the listeners after the initial selection, to not trigger them on init.
        comboBox.addItemListener(evt -> {
            if (evt.getStateChange() == ItemEvent.SELECTED && !popupOpen) {
                commit();
            }
        });
        comboBox.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                popupOpen = true;
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
                popupOpen = false;
                commit();
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
                comboBox.setSelectedItem(committedItem);
            }
        });

        this.add(label);
        this.add(comboBox);
    }

    private void commit() {
        T item = getSelectedItem();
        if (!Objects.equals(item, committedItem)) {
            committedItem = item;
            onChange.accept(item);
        }
    }

    @SuppressWarnings("unchecked")
    private T getSelectedItem() {
        return (T) comboBox.getSelectedItem();
    }

    @Override
    public boolean isEnabled() {
        return comboBox.isEnabled();
    }

    @Override
    public void setEnabled(boolean enabled) {
        comboBox.setEnabled(enabled);
    }

    String getLabelText() {
        return label.getText();
    }

    JComboBox<T> getComboBox() {
        return comboBox;
    }

}

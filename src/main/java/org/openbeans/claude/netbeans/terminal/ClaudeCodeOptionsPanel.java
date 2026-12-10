package org.openbeans.claude.netbeans.terminal;

import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.beans.PropertyEditor;
import java.beans.PropertyEditorManager;
import java.io.File;
import java.util.Arrays;
import java.util.prefs.Preferences;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.openide.DialogDescriptor;
import org.openide.DialogDisplayer;
import org.openide.util.NbBundle;

final class ClaudeCodeOptionsPanel extends JPanel {

    private static final String FALLBACK_AUTO_SENTINEL = "__auto__";

    private final ClaudeCodeOptionsPanelController controller;
    private JComboBox<String> themeCombo;
    private JLabel fontLabel;
    private JButton fontButton;
    private JComboBox<String> fallbackFontCombo;
    private JTextField cliPathField;
    private JButton cliPathBrowse;
    private JTextField ideKeysField;
    private JCheckBox planPreviewCheck;

    private String currentFontFamily;
    private int currentFontSize;

    ClaudeCodeOptionsPanel(ClaudeCodeOptionsPanelController controller) {
        this.controller = controller;
        initComponents();
    }

    private void initComponents() {
        setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        setLayout(new GridBagLayout());

        themeCombo = new JComboBox<>(new String[]{
            ClaudeTerminalSettings.THEME_DARK,
            ClaudeTerminalSettings.THEME_LIGHT
        });
        themeCombo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(
                    javax.swing.JList<?> list, Object value, int index,
                    boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (ClaudeTerminalSettings.THEME_DARK.equals(value)) {
                    setText(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsValue_ThemeDark"));
                } else if (ClaudeTerminalSettings.THEME_LIGHT.equals(value)) {
                    setText(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsValue_ThemeLight"));
                }
                return this;
            }
        });
        themeCombo.addActionListener(e -> controller.markChanged());

        fontLabel = new JLabel();
        fontButton = new JButton(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsLabel_ChooseFont"));
        fontButton.addActionListener(e -> openFontChooser());

        // Fallback font combo: "(Auto detect)" plus every installed family.
        // Auto stores an empty preference, which triggers the runtime
        // probe in ClaudeTerminalSettings.detectFallbackFontFamily().
        fallbackFontCombo = new JComboBox<>(buildFallbackFontModel());
        fallbackFontCombo.setEditable(true);
        fallbackFontCombo.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value,
                    int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (FALLBACK_AUTO_SENTINEL.equals(value)) {
                    setText(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsValue_FallbackAuto"));
                }
                return this;
            }
        });
        fallbackFontCombo.addActionListener(e -> controller.markChanged());

        cliPathField = new JTextField();
        cliPathField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { controller.markChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { controller.markChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { controller.markChanged(); }
        });
        cliPathBrowse = new JButton(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsLabel_Browse"));
        cliPathBrowse.addActionListener(e -> browseForCli());

        ideKeysField = new JTextField();
        ideKeysField.setToolTipText(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsTip_IdeKeys"));
        ideKeysField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { controller.markChanged(); }
            @Override public void removeUpdate(DocumentEvent e) { controller.markChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { controller.markChanged(); }
        });

        addRow(0, "OptionsLabel_Theme", themeCombo);

        // Font label + Choose button on the same row
        JPanel fontRow = new JPanel(new GridBagLayout());
        GridBagConstraints fl = new GridBagConstraints();
        fl.gridx = 0;
        fl.fill = GridBagConstraints.HORIZONTAL;
        fl.weightx = 1;
        fl.insets = new Insets(0, 0, 0, 8);
        fontRow.add(fontLabel, fl);
        GridBagConstraints fb = new GridBagConstraints();
        fb.gridx = 1;
        fb.fill = GridBagConstraints.NONE;
        fb.anchor = GridBagConstraints.EAST;
        fontRow.add(fontButton, fb);
        addRow(1, "OptionsLabel_Font", fontRow);
        addRow(2, "OptionsLabel_FallbackFont", fallbackFontCombo);

        // CLI path field + browse button
        JPanel cliRow = new JPanel(new GridBagLayout());
        GridBagConstraints cf = new GridBagConstraints();
        cf.gridx = 0;
        cf.fill = GridBagConstraints.HORIZONTAL;
        cf.weightx = 1;
        cf.insets = new Insets(0, 0, 0, 8);
        cliRow.add(cliPathField, cf);
        GridBagConstraints cb = new GridBagConstraints();
        cb.gridx = 1;
        cb.fill = GridBagConstraints.NONE;
        cb.anchor = GridBagConstraints.EAST;
        cliRow.add(cliPathBrowse, cb);
        addRow(3, "OptionsLabel_CliPath", cliRow);
        addRow(4, "OptionsLabel_IdeKeys", ideKeysField);
        planPreviewCheck = new JCheckBox(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsCheck_PlanPreview"));
        planPreviewCheck.addActionListener(e -> controller.markChanged());
        addRow(5, "OptionsLabel_Plans", planPreviewCheck);

        GridBagConstraints note = new GridBagConstraints();
        note.gridx = 0;
        note.gridy = 6;
        note.gridwidth = 2;
        note.anchor = GridBagConstraints.WEST;
        note.insets = new Insets(12, 4, 4, 4);
        add(new JLabel(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsLabel_Note")), note);

        GridBagConstraints filler = new GridBagConstraints();
        filler.gridx = 0;
        filler.gridy = 7;
        filler.gridwidth = 2;
        filler.weightx = 1;
        filler.weighty = 1;
        filler.fill = GridBagConstraints.BOTH;
        add(new JPanel(), filler);
    }

    private DefaultComboBoxModel<String> buildFallbackFontModel() {
        DefaultComboBoxModel<String> model = new DefaultComboBoxModel<>();
        model.addElement(FALLBACK_AUTO_SENTINEL);
        String[] families = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getAvailableFontFamilyNames();
        Arrays.sort(families, String.CASE_INSENSITIVE_ORDER);
        for (String f : families) {
            model.addElement(f);
        }
        return model;
    }

    private void browseForCli() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "OptionsLabel_CliBrowseTitle"));
        chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
        String existing = cliPathField.getText();
        if (existing != null && !existing.isEmpty()) {
            File f = new File(existing);
            if (f.exists()) {
                chooser.setSelectedFile(f);
            }
        }
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            cliPathField.setText(chooser.getSelectedFile().getAbsolutePath());
        }
    }

    private void openFontChooser() {
        PropertyEditor editor = PropertyEditorManager.findEditor(Font.class);
        if (editor == null || !editor.supportsCustomEditor()) {
            return;
        }
        editor.setValue(new Font(currentFontFamily, Font.PLAIN, currentFontSize));
        Component custom = editor.getCustomEditor();
        DialogDescriptor dd = new DialogDescriptor(
                custom,
                NbBundle.getMessage(ClaudeCodeOptionsPanel.class, "FontChooser_Title"));
        Object result = DialogDisplayer.getDefault().notify(dd);
        if (result == DialogDescriptor.OK_OPTION) {
            Object value = editor.getValue();
            if (value instanceof Font) {
                Font chosen = (Font) value;
                currentFontFamily = chosen.getFamily();
                currentFontSize = chosen.getSize();
                updateFontLabel();
                controller.markChanged();
            }
        }
    }

    private void updateFontLabel() {
        fontLabel.setText(currentFontFamily + ", " + currentFontSize + " pt");
        fontLabel.setFont(new Font(currentFontFamily, Font.PLAIN, currentFontSize));
    }

    private void addRow(int row, String labelKey, JComponent field) {
        GridBagConstraints labelC = new GridBagConstraints();
        labelC.gridx = 0;
        labelC.gridy = row;
        labelC.anchor = GridBagConstraints.WEST;
        labelC.insets = new Insets(4, 4, 4, 8);
        add(new JLabel(NbBundle.getMessage(ClaudeCodeOptionsPanel.class, labelKey)), labelC);

        GridBagConstraints fieldC = new GridBagConstraints();
        fieldC.gridx = 1;
        fieldC.gridy = row;
        fieldC.fill = GridBagConstraints.HORIZONTAL;
        fieldC.weightx = 1;
        fieldC.insets = new Insets(4, 4, 4, 4);
        add(field, fieldC);
    }

    void load() {
        themeCombo.setSelectedItem(ClaudeTerminalSettings.getTheme());
        currentFontFamily = ClaudeTerminalSettings.getFontFamily();
        currentFontSize = ClaudeTerminalSettings.getFontSize();
        updateFontLabel();
        // Read the *raw* preference (not the auto-detected resolution) so
        // that "(Auto detect)" stays selected unless the user explicitly
        // pinned a font.
        String rawFallback = ClaudeTerminalSettings.prefs()
                .get(ClaudeTerminalSettings.KEY_FALLBACK_FONT_FAMILY, "");
        fallbackFontCombo.setSelectedItem(
                (rawFallback == null || rawFallback.isEmpty()) ? FALLBACK_AUTO_SENTINEL : rawFallback);
        cliPathField.setText(ClaudeTerminalSettings.getCliPath());
        ideKeysField.setText(ClaudeTerminalSettings.getIdeKeys());
        planPreviewCheck.setSelected(ClaudeTerminalSettings.isPlanPreviewEnabled());
    }

    void store() {
        Preferences p = ClaudeTerminalSettings.prefs();
        Object theme = themeCombo.getSelectedItem();
        if (theme != null) {
            p.put(ClaudeTerminalSettings.KEY_THEME, theme.toString());
        }
        if (currentFontFamily != null && !currentFontFamily.isEmpty()) {
            p.put(ClaudeTerminalSettings.KEY_FONT_FAMILY, currentFontFamily);
        }
        if (currentFontSize > 0) {
            p.putInt(ClaudeTerminalSettings.KEY_FONT_SIZE, currentFontSize);
        }
        Object selectedFallback = fallbackFontCombo.getSelectedItem();
        String fallbackValue = (selectedFallback == null
                || FALLBACK_AUTO_SENTINEL.equals(selectedFallback)
                || selectedFallback.toString().trim().isEmpty())
                ? "" : selectedFallback.toString().trim();
        p.put(ClaudeTerminalSettings.KEY_FALLBACK_FONT_FAMILY, fallbackValue);
        String cli = cliPathField.getText();
        if (cli == null) {
            cli = "";
        }
        p.put(ClaudeTerminalSettings.KEY_CLI_PATH, cli.trim());
        String ideKeys = ideKeysField.getText();
        p.put(ClaudeTerminalSettings.KEY_IDE_KEYS, ideKeys == null ? "" : ideKeys.trim());
        p.putBoolean(ClaudeTerminalSettings.KEY_PLAN_PREVIEW, planPreviewCheck.isSelected());
    }

    boolean valid() {
        return currentFontFamily != null && currentFontSize > 0;
    }
}
